# Notes API

Small Kotlin/Ktor REST API backed by PostgreSQL. Search uses BM25 scoring (`k1=1.2`, `b=0.75`) calculated over the title and content corpus at query time.

## Run

```sh
docker compose up -d
gradle run
```

The service listens on `http://localhost:8080`. Configure it with `DATABASE_URL`, `DATABASE_USER`, `DATABASE_PASSWORD`, and `PORT` as needed. Flyway applies the schema migration on startup.

`./gradlew test` starts an isolated `postgres:17-alpine` container through Testcontainers and verifies migrations, CRUD persistence, and BM25 ranking. Docker must be running.

## API

```sh
curl -X POST http://localhost:8080/notes \
  -H 'content-type: application/json' \
  -d '{"title":"Postgres search","content":"Use BM25 to rank note results."}'

curl 'http://localhost:8080/notes/search?q=postgres+bm25'
curl http://localhost:8080/notes
curl http://localhost:8080/health
```

Endpoints: `POST /notes`, `GET /notes`, `GET /notes/{id}`, `PUT /notes/{id}`, `DELETE /notes/{id}`, and `GET /notes/search?q=...`.
