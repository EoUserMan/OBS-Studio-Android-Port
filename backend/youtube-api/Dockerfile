FROM rust:1.83-bookworm AS build
WORKDIR /app
COPY Cargo.toml .
COPY src ./src
RUN cargo build --release

FROM debian:bookworm-slim
RUN apt-get update && apt-get install -y ca-certificates && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /app/target/release/obs-youtube-backend /usr/local/bin/obs-youtube-backend
EXPOSE 8080
CMD ["obs-youtube-backend"]
