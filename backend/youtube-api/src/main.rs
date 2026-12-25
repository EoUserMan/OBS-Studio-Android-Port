use axum::{
    extract::{DefaultBodyLimit, Multipart, State},
    http::{header, HeaderMap, StatusCode},
    response::IntoResponse,
    routing::{get, post},
    Json, Router,
};
use chrono::{Duration, Utc};
use jsonwebtoken::{decode, encode, DecodingKey, EncodingKey, Header, Validation};
use reqwest::Client;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use sqlx::{sqlite::SqlitePoolOptions, SqlitePool};
use std::{env, net::SocketAddr};
use anyhow::{anyhow, Context, Result};

#[derive(Clone)]
struct AppState {
    db: SqlitePool,
    http: Client,
    google_client_id: String,
    google_client_secret: String,
    jwt_secret: String,
}

#[derive(Deserialize)]
struct ExchangeRequest {
    code: String,
}

#[derive(Serialize)]
struct ExchangeResponse {
    session_token: String,
    email: String,
}

#[derive(Serialize, Deserialize)]
struct Claims {
    sub: String,
    email: String,
    exp: usize,
    iat: usize,
}

#[derive(Deserialize)]
struct GoogleToken {
    access_token: String,
    refresh_token: Option<String>,
    id_token: Option<String>,
    expires_in: Option<u64>,
}

async fn health() -> Json<Value> {
    Json(json!({"ok": true, "service": "obs-youtube-api"}))
}

async fn exchange(
    State(state): State<AppState>,
    Json(input): Json<ExchangeRequest>,
) -> Result<Json<ExchangeResponse>, ApiError> {
    if input.code.trim().is_empty() {
        return Err(ApiError::bad("Código OAuth ausente."));
    }

    let token: GoogleToken = state.http
        .post("https://oauth2.googleapis.com/token")
        .form(&[
            ("code", input.code.as_str()),
            ("client_id", state.google_client_id.as_str()),
            ("client_secret", state.google_client_secret.as_str()),
            ("redirect_uri", ""),
            ("grant_type", "authorization_code"),
        ])
        .send().await.map_err(ApiError::internal)?
        .error_for_status().map_err(ApiError::internal)?
        .json().await.map_err(ApiError::internal)?;

    let id_token = token.id_token.ok_or_else(|| ApiError::bad("Google não retornou id_token. Reconecte a conta."))?;
    let identity: Value = state.http
        .get("https://oauth2.googleapis.com/tokeninfo")
        .query(&[("id_token", id_token)])
        .send().await.map_err(ApiError::internal)?
        .error_for_status().map_err(ApiError::internal)?
        .json().await.map_err(ApiError::internal)?;

    if identity["aud"].as_str() != Some(state.google_client_id.as_str())
        || identity["email_verified"].as_str() != Some("true") {
        return Err(ApiError::bad("A identidade Google não pôde ser validada."));
    }
    let email = identity["email"].as_str().ok_or_else(|| ApiError::bad("Conta Google sem e-mail verificado."))?.to_lowercase();
    let refresh = token.refresh_token.ok_or_else(|| ApiError::bad("O Google não enviou refresh token. Remova a autorização antiga do OBS Android na sua Conta Google e conecte novamente."))?;

    sqlx::query("INSERT INTO youtube_accounts(email, refresh_token) VALUES(?, ?) ON CONFLICT(email) DO UPDATE SET refresh_token=excluded.refresh_token")
        .bind(&email).bind(refresh).execute(&state.db).await.map_err(ApiError::internal)?;

    let now = Utc::now();
    let claims = Claims {
        sub: email.clone(),
        email: email.clone(),
        iat: now.timestamp() as usize,
        exp: (now + Duration::days(14)).timestamp() as usize,
    };
    let session_token = encode(&Header::default(), &claims, &EncodingKey::from_secret(state.jwt_secret.as_bytes()))
        .map_err(ApiError::internal)?;

    Ok(Json(ExchangeResponse { session_token, email }))
}

async fn update_metadata(
    State(state): State<AppState>,
    headers: HeaderMap,
    mut multipart: Multipart,
) -> Result<Json<Value>, ApiError> {
    let email = authenticate(&state, &headers)?;
    let mut title = None;
    let mut description = None;
    let mut image: Option<(Vec<u8>, String)> = None;

    while let Some(field) = multipart.next_field().await.map_err(ApiError::internal)? {
        let name = field.name().unwrap_or("").to_string();
        if name == "title" {
            title = Some(field.text().await.map_err(ApiError::internal)?);
        } else if name == "description" {
            description = Some(field.text().await.map_err(ApiError::internal)?);
        } else if name == "thumbnail" {
            let mime = field.content_type().unwrap_or("image/jpeg").to_string();
            let bytes = field.bytes().await.map_err(ApiError::internal)?.to_vec();
            if bytes.is_empty() || bytes.len() > 2_000_000 {
                return Err(ApiError::bad("A miniatura deve ter até 2 MB."));
            }
            if !mime.starts_with("image/") {
                return Err(ApiError::bad("A miniatura precisa ser uma imagem."));
            }
            image = Some((bytes, mime));
        }
    }

    let title = title.unwrap_or_default().trim().to_string();
    let description = description.unwrap_or_default();
    if title.is_empty() || title.len() > 100 {
        return Err(ApiError::bad("O título precisa ter entre 1 e 100 caracteres."));
    }
    if description.len() > 5000 {
        return Err(ApiError::bad("A descrição excede 5.000 caracteres."));
    }
    let (refresh_token,): (String,) = sqlx::query_as("SELECT refresh_token FROM youtube_accounts WHERE email = ?")
        .bind(&email).fetch_one(&state.db).await.map_err(|_| ApiError::bad("Conta do YouTube não conectada. Conecte novamente pelo aplicativo."))?;

    let access = refresh_access_token(&state, &refresh_token).await.map_err(ApiError::internal)?;
    let broadcast = find_broadcast(&state.http, &access).await.map_err(ApiError::internal)?;
    let broadcast_id = broadcast["id"].as_str().ok_or_else(|| ApiError::bad("A transmissão encontrada não possui ID."))?.to_string();
    let mut snippet = broadcast["snippet"].clone();
    snippet["title"] = json!(title);
    snippet["description"] = json!(description);

    state.http.put("https://www.googleapis.com/youtube/v3/liveBroadcasts")
        .query(&[("part", "snippet")])
        .bearer_auth(&access)
        .json(&json!({"id": broadcast_id, "snippet": snippet}))
        .send().await.map_err(ApiError::internal)?
        .error_for_status().map_err(ApiError::internal)?;

    let (bytes, mime) = image.ok_or_else(|| ApiError::bad("Miniatura ausente. Selecione uma imagem no aplicativo."))?;
    let part = reqwest::multipart::Part::bytes(bytes)
        .file_name("obs-thumbnail.jpg")
        .mime_str(&mime).map_err(ApiError::internal)?;
    let form = reqwest::multipart::Form::new().part("media", part);
    state.http.post("https://www.googleapis.com/upload/youtube/v3/thumbnails/set")
        .query(&[("videoId", broadcast_id.as_str())])
        .bearer_auth(&access)
        .multipart(form)
        .send().await.map_err(ApiError::internal)?
        .error_for_status().map_err(ApiError::internal)?;

    Ok(Json(json!({
        "ok": true,
        "broadcast_id": broadcast_id,
        "title": title,
        "thumbnail_uploaded": true
    })))
}

async fn refresh_access_token(state: &AppState, refresh: &str) -> Result<String> {
    let response: Value = state.http.post("https://oauth2.googleapis.com/token")
        .form(&[
            ("client_id", state.google_client_id.as_str()),
            ("client_secret", state.google_client_secret.as_str()),
            ("refresh_token", refresh),
            ("grant_type", "refresh_token"),
        ])
        .send().await?.error_for_status()?.json().await?;
    response["access_token"].as_str().map(str::to_owned).ok_or_else(|| anyhow!("Google não retornou access_token"))
}

async fn find_broadcast(http: &Client, access: &str) -> Result<Value> {
    for status in ["upcoming", "active"] {
        let result: Value = http.get("https://www.googleapis.com/youtube/v3/liveBroadcasts")
            .query(&[
                ("part", "id,snippet,status"),
                ("mine", "true"),
                ("broadcastStatus", status),
                ("maxResults", "50"),
            ])
            .bearer_auth(access)
            .send().await?.error_for_status()?.json().await?;
        if let Some(first) = result["items"].as_array().and_then(|items| items.first()) {
            return Ok(first.clone());
        }
    }
    Err(anyhow!("Nenhuma transmissão futura ou ativa foi encontrada no canal. Crie a transmissão no YouTube Studio antes de iniciar pelo OBS Android."))
}

fn authenticate(state: &AppState, headers: &HeaderMap) -> Result<String, ApiError> {
    let value = headers.get(header::AUTHORIZATION).and_then(|v| v.to_str().ok()).unwrap_or("");
    let token = value.strip_prefix("Bearer ").ok_or_else(|| ApiError::unauthorized())?;
    let data = decode::<Claims>(token, &DecodingKey::from_secret(state.jwt_secret.as_bytes()), &Validation::default())
        .map_err(|_| ApiError::unauthorized())?;
    Ok(data.claims.email)
}

#[derive(Debug)]
struct ApiError(StatusCode, String);
impl ApiError {
    fn bad(message: &str) -> Self { Self(StatusCode::BAD_REQUEST, message.to_string()) }
    fn unauthorized() -> Self { Self(StatusCode::UNAUTHORIZED, "Sessão inválida. Conecte o YouTube novamente.".into()) }
    fn internal<E: std::fmt::Display>(error: E) -> Self {
        eprintln!("backend error: {error}");
        Self(StatusCode::BAD_GATEWAY, "Falha ao comunicar com o Google/YouTube. Confira a autorização e tente novamente.".into())
    }
}
impl IntoResponse for ApiError {
    fn into_response(self) -> axum::response::Response {
        (self.0, Json(json!({"error": self.1}))).into_response()
    }
}

#[tokio::main]
async fn main() -> Result<()> {
    let database_url = env::var("DATABASE_URL").unwrap_or_else(|_| "sqlite:///var/data/obs-youtube.db".into());
    let options = sqlx::sqlite::SqliteConnectOptions::from_str(&database_url)
        .context("DATABASE_URL inválida")?.create_if_missing(true);
    let db = SqlitePoolOptions::new().max_connections(5).connect_with(options).await?;
    sqlx::query("CREATE TABLE IF NOT EXISTS youtube_accounts(email TEXT PRIMARY KEY, refresh_token TEXT NOT NULL)")
        .execute(&db).await?;

    let state = AppState {
        db,
        http: Client::new(),
        google_client_id: env::var("GOOGLE_CLIENT_ID").context("Defina GOOGLE_CLIENT_ID")?,
        google_client_secret: env::var("GOOGLE_CLIENT_SECRET").context("Defina GOOGLE_CLIENT_SECRET")?,
        jwt_secret: env::var("SESSION_SECRET").context("Defina SESSION_SECRET")?,
    };
    let app = Router::new()
        .route("/health", get(health))
        .route("/oauth/exchange", post(exchange))
        .route("/youtube/metadata", post(update_metadata))
        .layer(DefaultBodyLimit::max(2_500_000))
        .with_state(state);
    let addr: SocketAddr = format!("0.0.0.0:{}", env::var("PORT").unwrap_or_else(|_| "8080".into())).parse()?;
    let listener = tokio::net::TcpListener::bind(addr).await?;
    axum::serve(listener, app).await?;
    Ok(())
}

use std::str::FromStr;
