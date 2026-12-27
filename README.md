# DevPilot — AI-Powered Codebase Intelligence & RAG Chat

<p align="center">
  <img src="https://img.shields.io/badge/Java-17%20%2F%2021-orange?style=for-the-badge&logo=openjdk" alt="Java 17 / 21" />
  <img src="https://img.shields.io/badge/Spring%20Boot-4.1.3-brightgreen?style=for-the-badge&logo=springboot" alt="Spring Boot 4.1.3" />
  <img src="https://img.shields.io/badge/Spring%20AI-2.0.1-6DB33F?style=for-the-badge&logo=spring" alt="Spring AI 2.0.1" />
  <img src="https://img.shields.io/badge/React-19.3-blue?style=for-the-badge&logo=react" alt="React 19.3" />
  <img src="https://img.shields.io/badge/Vite-8.3-purple?style=for-the-badge&logo=vite" alt="Vite 8.3" />
  <img src="https://img.shields.io/badge/MySQL%20%2F%20TiDB-8.4-4479A1?style=for-the-badge&logo=mysql&logoColor=white" alt="MySQL 8.4 / TiDB" />
  <img src="https://img.shields.io/badge/Qdrant-Vector%20DB-red?style=for-the-badge&logo=qdrant" alt="Qdrant" />
  <img src="https://img.shields.io/badge/Groq-LPU%20Inference-F55036?style=for-the-badge" alt="Groq" />
</p>

---

## Live Deployment

- **Frontend (Vercel):** [https://dev-pilot-sooty.vercel.app](https://dev-pilot-sooty.vercel.app)
- **Backend API (Render):** [https://devpilot-backend-dihb.onrender.com](https://devpilot-backend-dihb.onrender.com)

> **Note:** On free-tier hosting, the Render backend container may take ~30–50 seconds to wake up on the first request after inactivity.

---

## Overview

**DevPilot** is an AI-powered developer assistant that lets engineers connect their GitHub account, index any repository, and ask technical questions grounded directly in their source code. Built with a **Retrieval-Augmented Generation (RAG)** pipeline on **Spring Boot + Spring AI**, **React + Vite**, **MySQL / TiDB Cloud**, and **Qdrant**, DevPilot chunks repository files into vector embeddings, retrieves the most relevant snippets per query, and streams answers in real time with file-level citations.

---

## Key Features

- **GitHub OAuth2 Authentication & Encrypted Tokens:** One-click GitHub login (`read:user`, `repo` scopes) with HTTP-only session cookies (`DEVPILOT_SESSION`) configured for cross-site HTTPS (`SameSite=None`, `Secure=true`, `server.forward-headers-strategy=framework`) and AES token encryption at rest via Spring Security Crypto (`Encryptors.text`).
- **Asynchronous GitHub Repository Indexing:** Fetches recursive repository trees via the GitHub REST API (`GithubApiClient` + `GitHubRateLimiter`), skips binaries, lockfiles, hidden files, and build directories (`CodeFileFilter`), splits source files with `TokenTextSplitter` (`CodeChunker`), and tracks live progress (`PENDING` → `INDEXING` → `READY` / `FAILED`).
- **Re-Index & Reset All Controls:** Re-index individual repositories anytime from the chat sidebar or dashboard card, or wipe all indexed vectors and reset repository statuses back to `PENDING` via the **Reset all** button (`POST /api/repos/reset-all-indexing`) with an `AlertDialog` confirmation.
- **Non-Blocking Qdrant Integration (`QdrantConfig` + `IndexingService`):** Configures `QdrantClient` with a 15-second gRPC timeout and `checkCompatibility=false` so startup never hangs. Schema initialization runs safely during indexing (`ensureCollectionReady()` + `ensureRepoIdPayloadIndex()`) with 15-second timeouts.
- **Resilient Vector Retrieval (`CodeContextRetriever`):** Runs filtered top-`8` similarity searches scoped by `repoId` (`Keyword` index), with automatic fallback to unfiltered search + in-memory repository filtering if a Qdrant payload index is missing.
- **Resilient Embeddings (`ResilientEmbeddingModel`):** Supports external OpenAI-compatible embedding models and automatically falls back to deterministic 1536-dimensional local embeddings (`DIMENSIONS = 1536`) for chat-only providers like Groq or API quota failures.
- **Real-Time Streaming Chat (Groq + SSE):** Streams assistant tokens over Server-Sent Events (`text/event-stream`) using `openai/gpt-oss-120b` on Groq's OpenAI-compatible API, rendered with `streamdown` and `shiki` syntax highlighting plus clickable citation chips.
- **Persistent Multi-Session History:** Stores chat sessions (`chat_sessions`) and conversation messages with JSON-serialized citations (`chat_messages`) in MySQL / TiDB Cloud.
- **Modern UI & Theme Support:** Built with React 19, Tailwind CSS v4, Base UI / shadcn components, TanStack React Query v5, and Light/Dark/System themes.

---

## Architecture

### High-Level System Diagram

```
                                  ┌────────────────────────┐
                                  │     GitHub OAuth2      │
                                  │   & GitHub REST API    │
                                  └───────────▲────────────┘
                                              │ OAuth / Repo Trees & Files
                                              │
┌─────────────────┐   REST & SSE (JSON)   ┌───┴────────────────┐      gRPC (15s)  ┌─────────────────┐
│  React 19 SPA   │ ◄───────────────────► │  Spring Boot 4.1   │ ───────────────► │  Qdrant Cloud   │
│ (Vite + Vercel) │   Session Cookie      │  (Render / Docker) │                  │ (Vector Store)  │
└─────────────────┘                       └───┬────────────┬───┘                  └─────────────────┘
                                              │            │
                                         JDBC │            │ HTTPS (Streaming LLM)
                                              ▼            ▼
                                      ┌──────────────┐   ┌─────────────────┐
                                      │ MySQL / TiDB │   │  Groq LPU API   │
                                      │ (TiDB Cloud) │   │ openai/gpt-oss- │
                                      │              │   │      120b       │
                                      └──────────────┘   └─────────────────┘
```

### RAG Pipeline Flow

1. **Indexing (`IndexingService` on `@Async("indexingExecutor")`)**
   - Ensures the Qdrant collection (`devpilot_code`, `Distance.Cosine`, size `1536`) and `repoId` `Keyword` payload index exist (`ensureCollectionReady`, `ensureRepoIdPayloadIndex`).
   - Deletes any prior vectors for the repository (`deleteExistingVectors`).
   - Fetches the GitHub tree (`getRepoTree`) and filters eligible code/config files up to `100 KB` (`CodeFileFilter`).
   - Prepends `// File: <path>\n`, splits text into token chunks (`CodeChunker` with `chunk-size: 800`), attaches metadata (`repoId`, `filePath`, `language`, `chunkIndex`), and upserts in batches of `32` (`VECTOR_BATCH_SIZE`).
   - Updates progress every `5` files in MySQL/TiDB (`INDEXING` → `READY`).

2. **Query & Streaming (`ChatService` → `CodeContextRetriever` → `ChatStreamHandler`)**
   - Saves the user message to `chat_messages`.
   - Retrieves up to `8` (`TOP_K_CHUNKS`) relevant chunks from Qdrant scoped to `repositoryId` (with automatic in-memory filter fallback if needed).
   - Builds grounded system & user prompts (`ChatPromptBuilder`) enforcing answers based strictly on retrieved context with file/line citations.
   - Streams SSE events (`user_message`, `token`, `assistant_message`, `done`) to the client and persists the assistant reply + citations.

---

## Code File Filtering & Chunking Rules

`CodeFileFilter` automatically skips build/dependency folders, lockfiles, hidden files, and files over `100 KB` (`app.indexing.max-file-bytes=102400`):

- **Skipped directories:** `node_modules`, `.git`, `dist`, `build`, `target`, `.next`, `vendor`, `__pycache__`, `.idea`, `.vscode`, `coverage`, `out`
- **Skipped lockfiles:** `package-lock.json`, `yarn.lock`, `pnpm-lock.yaml`, `composer.lock`, `cargo.lock`, `poetry.lock`
- **Supported file types:** `java`, `kt`, `kts`, `scala`, `ts`, `tsx`, `js`, `jsx`, `mjs`, `cjs`, `py`, `go`, `rs`, `rb`, `php`, `c`, `h`, `cpp`, `hpp`, `cs`, `swift`, `m`, `mm`, `md`, `mdx`, `txt`, `yml`, `yaml`, `json`, `toml`, `xml`, `properties`, `gradle`, `sql`, `sh`, `bash`, `zsh`, `dockerfile`, `makefile`, `html`, `css`, `scss`, `sass`, `vue`, `svelte`

---

## Database Schema (JPA / Hibernate)

Managed automatically via `spring.jpa.hibernate.ddl-auto=update`:

| Table | Entity | Purpose |
| :--- | :--- | :--- |
| `users` | `User` | Stores GitHub user ID, username, display name, avatar URL, scopes, and encrypted `access_token` (`TEXT`) |
| `repositories` | `Repository` | Tracks synced repos per user (`unique(user_id, github_repo_id)`), `index_status` (`PENDING`, `INDEXING`, `READY`, `FAILED`), file/chunk counts, and error details |
| `chat_sessions` | `ChatSession` | Stores chat threads scoped by `user_id` and `repository_id` |
| `chat_messages` | `ChatMessage` | Stores `USER` / `ASSISTANT` messages (`TEXT`) and JSON-serialized `citations` (`TEXT`) |

---

## Tech Stack

| Layer | Technology | Details |
| :--- | :--- | :--- |
| **Backend** | Java 17 (compiled) / Java 21 (Docker), Spring Boot 4.1.3 | WebMVC, Data JPA, Validation, Actuator, `@Async` executor (`core=2`, `max=4`, `queue=50`) |
| **AI & RAG** | Spring AI 2.0.1 | `spring-ai-starter-model-openai`, `spring-ai-starter-vector-store-qdrant` |
| **LLM Inference** | Groq Cloud API | OpenAI-compatible chat endpoint, default model `openai/gpt-oss-120b` |
| **Security** | Spring Security + OAuth2 Client | GitHub OAuth2 login, `DEVPILOT_SESSION` HTTP-only cookie, Spring Crypto AES text encryption |
| **Database** | MySQL 8.4 / TiDB Cloud (`mysql-connector-j`) | Relational persistence (`ddl-auto=update`, `open-in-view=false`) |
| **Vector Store** | Qdrant (`qdrant/qdrant`, `client-1.18.0`) | gRPC vector similarity search & metadata filtering (`devpilot_code` collection, 15s timeout) |
| **Frontend** | React 19.3, Vite 8.3, Tailwind CSS v4 | React Router v7, TanStack Query v5, Base UI, Lucide icons, Shiki, Streamdown |
| **Deployment** | Render (Docker), Vercel, TiDB Cloud, Qdrant Cloud | Production multi-cloud deployment + local Docker Compose |

---

## Project Structure

```
DEVPILOT/
├── backend/
│   ├── src/main/java/devPilot/backend/
│   │   ├── config/              # AppConfig, CorsConfig, CryptoConfig, EmbeddingConfig, QdrantConfig, SecurityConfig
│   │   ├── controllers/         # AuthController, RepoController, ChatController
│   │   ├── dto/                 # Request/Response records (Chat, Repo, User, Citation, IndexStatus)
│   │   ├── entity/              # JPA entities (User, Repository, ChatSession, ChatMessage, IndexStatus, MessageRole)
│   │   ├── exceptions/          # GlobalExceptionHandler & HTTP exceptions (BadRequest, NotFound, Unauthorized)
│   │   ├── repository/          # Spring Data JPA repositories
│   │   ├── security/            # AppUserPrincipal, CurrentUser, GithubOAuth2UserService
│   │   ├── services/
│   │   │   ├── ai/              # ChatPromptBuilder, ChatStreamHandler, CitationMapper, CodeContextRetriever, RagSettings, ResilientEmbeddingModel
│   │   │   ├── github/          # GithubApiClient, GitHubRateLimiter
│   │   │   ├── indexing/        # IndexingService, CodeChunker, CodeFileFilter
│   │   │   └── ChatService, RepoService, UserService
│   │   └── BackendApplication.java
│   ├── src/main/resources/
│   │   └── application.properties
│   ├── Dockerfile               # Multi-stage Maven + Temurin 21 JRE image (-XX:MaxRAMPercentage=75.0)
│   ├── pom.xml
│   └── mvnw / mvnw.cmd
├── client/
│   ├── src/
│   │   ├── components/
│   │   │   ├── chat/            # ChatView, ChatSidebar, ChatMessages, ChatComposer, CitationChips, IndexingState
│   │   │   ├── dashboard/       # RepoDashboard, DashboardHeader, RepoCard, OverviewDashboard, SettingsDashboard
│   │   │   ├── icons/           # Brand, GitHub, and language icons
│   │   │   ├── layout/          # AppShell, sidebar navigation
│   │   │   ├── providers/       # QueryProvider, RequireAuth, ThemeProvider
│   │   │   └── ui/              # Base UI / shadcn primitives (AlertDialog, Button, Card, CodeBlock, etc.)
│   │   ├── hooks/               # use-auth.js, use-chat.js, use-repos.js, use-highlighted-code.js
│   │   ├── lib/                 # api.js, stream-chat.js, highlighter.jsx, query-keys.js, utils.js
│   │   ├── pages/               # HomePage, Login, AuthCallback, Dashboard, Overview, Settings, ChatPage
│   │   └── App.jsx
│   ├── package.json
│   ├── vercel.json              # SPA fallback rewrite rules for Vercel
│   └── vite.config.js
├── docker/
│   └── mysql/init.sql           # Initial MySQL schema helper
├── docker-compose.yml           # Local MySQL 8.4 (3307) + Qdrant (6333/6334) containers
├── .env.example                 # Environment variable reference template
├── .gitignore
└── README.md
```

---

## REST & SSE API Reference

### Authentication (`/api/auth`)
| Method | Endpoint | Description |
| :--- | :--- | :--- |
| `GET` | `/api/auth/login-url` | Returns the GitHub OAuth2 authorization URL |
| `GET` | `/api/auth/me` | Returns the authenticated user's profile (`401` if unauthenticated) |
| `POST` | `/api/auth/logout` | Invalidates session and clears `DEVPILOT_SESSION` cookie (`204 No Content`) |

### Repositories & Indexing (`/api/repos`)
| Method | Endpoint | Description |
| :--- | :--- | :--- |
| `GET` | `/api/repos?refresh=true\|false` | Lists stored repos or syncs latest repos from GitHub |
| `GET` | `/api/repos/{id}` | Gets details and indexing state for one repository |
| `POST` | `/api/repos/{id}/index` | Starts asynchronous code indexing (`202 Accepted`) |
| `GET` | `/api/repos/{id}/status` | Polls indexing progress (`filesProcessed`, `filesTotal`, `chunkCount`) |
| `POST` | `/api/repos/reset-all-indexing` | Deletes vectors for user's indexed repos and resets all statuses to `PENDING` |

### Chat & RAG Streaming (`/api/chat/sessions`)
| Method | Endpoint | Description |
| :--- | :--- | :--- |
| `POST` | `/api/chat/sessions` | Creates a new chat session for a `READY` repository |
| `GET` | `/api/chat/sessions?repositoryId={uuid}` | Lists chat sessions for a repository |
| `GET` | `/api/chat/sessions/{id}` | Fetches persisted messages and citations for a session |
| `POST` | `/api/chat/sessions/{id}/messages` | Streams assistant reply via `text/event-stream` (`user_message`, `token`, `assistant_message`, `done`) |

---

## Local Development Setup

### Prerequisites
- **JDK 17+** (or JDK 21)
- **Node.js 18+** and **npm**
- **Docker Desktop** (for local MySQL 8.4 and Qdrant)
- A **GitHub OAuth App** ([Developer Settings](https://github.com/settings/developers))
- A **Groq API Key** ([Groq Console](https://console.groq.com))

### 1. Start MySQL & Qdrant with Docker

```bash
docker compose up -d
```

This starts:
- **MySQL 8.4** on `localhost:3307` (database: `devpilot`)
- **Qdrant REST / Dashboard** on `http://localhost:6333/dashboard`
- **Qdrant gRPC** on `localhost:6334`

### 2. Configure a Local GitHub OAuth App

In [GitHub Developer Settings → OAuth Apps](https://github.com/settings/developers):
- **Homepage URL:** `http://localhost:5173`
- **Authorization callback URL:** `http://localhost:8080/login/oauth2/code/github`

### 3. Configure Environment Variables

Set the required variables before starting the backend (see `.env.example`).  
For local HTTP (`localhost`), set `COOKIE_SAME_SITE=lax` and `COOKIE_SECURE=false`:

**Linux / macOS:**
```bash
export DB_URL="jdbc:mysql://localhost:3307/devpilot"
export DB_USERNAME="root"
export DB_PASSWORD="<your_mysql_password>"
export GROQ_API_KEY="<your_groq_api_key>"
export GITHUB_CLIENT_ID="<your_github_client_id>"
export GITHUB_CLIENT_SECRET="<your_github_client_secret>"
export FRONTEND_URL="http://localhost:5173"
export CORS_ALLOWED_ORIGINS="http://localhost:5173"
export COOKIE_SAME_SITE="lax"
export COOKIE_SECURE="false"
```

**Windows (PowerShell):**
```powershell
$env:DB_URL="jdbc:mysql://localhost:3307/devpilot"
$env:DB_USERNAME="root"
$env:DB_PASSWORD="<your_mysql_password>"
$env:GROQ_API_KEY="<your_groq_api_key>"
$env:GITHUB_CLIENT_ID="<your_github_client_id>"
$env:GITHUB_CLIENT_SECRET="<your_github_client_secret>"
$env:FRONTEND_URL="http://localhost:5173"
$env:CORS_ALLOWED_ORIGINS="http://localhost:5173"
$env:COOKIE_SAME_SITE="lax"
$env:COOKIE_SECURE="false"
```

### 4. Run the Spring Boot Backend

```bash
cd backend
./mvnw spring-boot:run
```
*(Windows PowerShell: `.\mvnw.cmd spring-boot:run`)* — runs at `http://localhost:8080`.

### 5. Run the React Frontend

Create `client/.env` (optional locally, defaults to `http://localhost:8080`):
```env
VITE_API_BASE_URL=http://localhost:8080
```

Start Vite:
```bash
cd client
npm install
npm run dev
```
The UI runs at `http://localhost:5173`.

---

## Environment Variables Reference

### Backend (`backend/src/main/resources/application.properties`)

| Variable | Description | Default |
| :--- | :--- | :--- |
| `PORT` | HTTP server port (`server.port`) | `8080` |
| `DB_URL` | MySQL / TiDB JDBC connection string | `jdbc:mysql://localhost:3307/devpilot` |
| `DB_USERNAME` | Database username | `root` |
| `DB_PASSWORD` | Database password | *(local default)* |
| `GROQ_BASE_URL` | OpenAI-compatible AI provider base URL | `https://api.groq.com/openai/v1` |
| `GROQ_API_KEY` | Groq API key | *Required* |
| `GROQ_CHAT_MODEL` | Chat model identifier | `openai/gpt-oss-120b` |
| `EMBEDDING_MODEL` | Embedding model name (used when non-Groq delegate is configured) | `text-embedding-3-small` |
| `GITHUB_CLIENT_ID` | GitHub OAuth2 Client ID | *Required* |
| `GITHUB_CLIENT_SECRET` | GitHub OAuth2 Client Secret | *Required* |
| `QDRANT_HOST` | Qdrant hostname (without `https://` or port) | `localhost` |
| `QDRANT_PORT` | Qdrant gRPC port | `6334` |
| `QDRANT_COLLECTION` | Qdrant collection name | `devpilot_code` |
| `QDRANT_USE_TLS` | Enable TLS for Qdrant gRPC (`true` for Qdrant Cloud) | `false` |
| `QDRANT_API_KEY` | Qdrant Cloud API key | *Empty locally* |
| `FRONTEND_URL` | Frontend origin used for OAuth success/failure redirects | `http://localhost:5173` |
| `CORS_ALLOWED_ORIGINS` | Comma-separated allowed frontend origins (also permits `https://*.vercel.app` & `http://localhost:*`) | `http://localhost:5173` |
| `COOKIE_SAME_SITE` | Session cookie `SameSite` policy (`none` for cross-site prod, `lax` for local) | `none` |
| `COOKIE_SECURE` | Session cookie `Secure` flag (`true` for HTTPS prod, `false` for local HTTP) | `true` |
| `TOKEN_ENCRYPTOR_PASSWORD` | Password for encrypting stored GitHub OAuth tokens | *Change in production* |
| `TOKEN_ENCRYPTOR_SALT` | Hex salt for Spring Crypto encryptor | *Change in production* |

### Frontend (`client`)

| Variable | Description | Default |
| :--- | :--- | :--- |
| `VITE_API_BASE_URL` | Base URL of the Spring Boot backend | `http://localhost:8080` |

---

## Production Deployment Guide (Render + Vercel + TiDB Cloud + Qdrant Cloud)

This project runs cleanly on a permanent free/starter multi-cloud architecture:

### 1. Provision Cloud Databases
- **MySQL-Compatible DB (TiDB Cloud Starter — Free Forever, No Credit Card):**
  1. Sign in at [tidbcloud.com](https://tidbcloud.com) and create a **Starter** cluster named `devpilot`.
  2. In **SQL Editor**, run `CREATE DATABASE IF NOT EXISTS devpilot;`.
  3. Click **Connect** → choose **Java(MySQL Connector)** → click **Generate Password**, and split the credentials cleanly for Spring Boot:
     ```text
     DB_URL=jdbc:mysql://<TIDB_HOST>:4000/devpilot?sslMode=VERIFY_IDENTITY
     DB_USERNAME=<PREFIX>.root
     DB_PASSWORD=<GENERATED_PASSWORD>
     ```
     *(If your Java runtime needs relaxed certificate verification, use `?sslMode=REQUIRED`.)*
- **Vector DB (Qdrant Cloud — Free Tier):**
  1. Create a Free Tier cluster at [cloud.qdrant.io](https://cloud.qdrant.io).
  2. Generate an API key and copy the cluster hostname (without `https://` and `:6333`).

### 2. Deploy Backend on Render
1. Create a **New Web Service** connected to your GitHub repo.
2. Configure:
   - **Root Directory:** `backend`
   - **Runtime:** `Docker` (`backend/Dockerfile` builds the Spring Boot JAR with Java 21 and configures `-XX:MaxRAMPercentage=75.0 -XX:+UseSerialGC` for Render's 512 MB container limit)
3. Add Environment Variables:
   - `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`
   - `QDRANT_HOST`, `QDRANT_PORT=6334`, `QDRANT_USE_TLS=true`, `QDRANT_API_KEY`
   - `GROQ_API_KEY`, `GROQ_CHAT_MODEL=openai/gpt-oss-120b`
   - `GITHUB_CLIENT_ID`, `GITHUB_CLIENT_SECRET`
   - `TOKEN_ENCRYPTOR_PASSWORD`, `TOKEN_ENCRYPTOR_SALT`
   - `FRONTEND_URL=https://<your-app>.vercel.app`
   - `CORS_ALLOWED_ORIGINS=https://<your-app>.vercel.app`
   - `COOKIE_SAME_SITE=none`, `COOKIE_SECURE=true`

### 3. Deploy Frontend on Vercel
1. Import the repository in Vercel.
2. Configure:
   - **Root Directory:** `client`
   - **Framework Preset:** `Vite`
   - **Build Command:** `npm run build`
   - **Output Directory:** `dist`
   - *(SPA routing fallback is handled by `client/vercel.json`)*
3. Add Environment Variable:
   - `VITE_API_BASE_URL=https://<your-backend>.onrender.com`

### 4. Update GitHub OAuth Callback URL
In [GitHub Developer Settings](https://github.com/settings/developers):
- **Homepage URL:** `https://<your-app>.vercel.app`
- **Authorization callback URL:** `https://<your-backend>.onrender.com/login/oauth2/code/github`

---

## Troubleshooting Notes

- **Cross-domain login fails with `401 Unauthorized`:** When frontend (`vercel.app`) and backend (`onrender.com`) are on different domains, browsers require `COOKIE_SAME_SITE=none`, `COOKIE_SECURE=true`, and `server.forward-headers-strategy=framework` (already configured in `application.properties`). Note that `GET /api/auth/me` returning `401` before signing in is normal.
- **Render deploy fails with `Port scan timeout reached`:** Previously caused when Spring AI's `initialize-schema=true` blocked the main thread waiting on Qdrant gRPC before Tomcat opened port `8080`. Fixed via `QdrantConfig.java` (15s timeout, `checkCompatibility=false`), `initialize-schema=false`, and lazy schema/index initialization inside `IndexingService`.
- **Database host `getaddrinfo failed` / `UnknownHostException`:** Managed database trials (such as Aiven's 30-day trial) expire and power down the host. Switch to a permanent free tier like TiDB Cloud Starter and update `DB_URL`, `DB_USERNAME`, and `DB_PASSWORD` in Render.
- **Qdrant Cloud free-tier cluster paused:** Qdrant Cloud suspends free clusters after inactivity. Wake/resume the cluster from `cloud.qdrant.io` if indexing or vector retrieval logs connection timeouts.
- **Qdrant `Index required but not found for "repoId"`:** `IndexingService` automatically creates the `Keyword` payload index for `repoId`, and `CodeContextRetriever` falls back to in-memory repository filtering if the index isn't present yet.

---

## License

This project is licensed under the MIT License.
