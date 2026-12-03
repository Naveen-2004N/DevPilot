# DevPilot — AI-Powered Codebase Intelligence & RAG Chat

<p align="center">
  <img src="https://img.shields.io/badge/Java-17%20%2F%2021-orange?style=for-the-badge&logo=openjdk" alt="Java 17 / 21" />
  <img src="https://img.shields.io/badge/Spring%20Boot-4.1.3-brightgreen?style=for-the-badge&logo=springboot" alt="Spring Boot 4.1.3" />
  <img src="https://img.shields.io/badge/Spring%20AI-2.0.1-6DB33F?style=for-the-badge&logo=spring" alt="Spring AI 2.0.1" />
  <img src="https://img.shields.io/badge/React-19-blue?style=for-the-badge&logo=react" alt="React 19" />
  <img src="https://img.shields.io/badge/Vite-8.3-purple?style=for-the-badge&logo=vite" alt="Vite 8.3" />
  <img src="https://img.shields.io/badge/MySQL-8.4-4479A1?style=for-the-badge&logo=mysql&logoColor=white" alt="MySQL 8.4" />
  <img src="https://img.shields.io/badge/Qdrant-Vector%20DB-red?style=for-the-badge&logo=qdrant" alt="Qdrant" />
  <img src="https://img.shields.io/badge/Groq-LPU%20Inference-F55036?style=for-the-badge" alt="Groq" />
</p>

---

## Live Deployment

- **Frontend (Vercel):** [https://dev-pilot-sooty.vercel.app](https://dev-pilot-sooty.vercel.app)
- **Backend API (Render):** [https://devpilot-backend-dihb.onrender.com](https://devpilot-backend-dihb.onrender.com)

> **Note:** On free-tier hosting, the backend service on Render may take ~30–50 seconds to wake up on the very first request after a period of inactivity.

---

## Overview

**DevPilot** is an AI-powered developer assistant that lets engineers connect their GitHub account, index any repository, and hold grounded technical conversations with their codebase. Built with a **Retrieval-Augmented Generation (RAG)** architecture on **Spring Boot + Spring AI**, **React + Vite**, **MySQL**, and **Qdrant**, DevPilot chunks source code into vector embeddings, searches semantically relevant files per question, and streams responses in real time with file-level citations.

---

## Key Features

- **GitHub OAuth2 Authentication:** One-click GitHub login (`read:user`, `repo` scopes) with HTTP-only session cookies (`DEVPILOT_SESSION`) and AES-encrypted OAuth access token storage via Spring Security Crypto (`Encryptors.text`).
- **Asynchronous Repository Indexing:** Fetches repository trees via the GitHub API, filters out binaries, lockfiles, hidden files, and build directories (`node_modules`, `.git`, `target`, `dist`, etc.), splits code with `TokenTextSplitter`, and tracks live indexing progress (`PENDING` → `INDEXING` → `READY` / `FAILED`).
- **One-Click Reset & Re-Indexing:** Re-index individual repositories from the chat sidebar or dashboard card, or clear all indexed vectors and statuses across all repositories at once using the **Reset all** button with confirmation dialog.
- **Resilient Vector Search (Qdrant):** Automatically ensures a `Keyword` payload index on `repoId` in Qdrant Cloud, performs filtered top-K similarity searches (`TOP_K = 8`), and falls back gracefully to unfiltered in-memory matching if needed.
- **Resilient Embeddings (`ResilientEmbeddingModel`):** Supports external embedding providers with automatic deterministic local vector fallback so repository indexing works reliably even without a paid embeddings key (ideal when using chat-only providers like Groq).
- **Ultra-Fast Streaming Chat (Groq + SSE):** Streams LLM responses token-by-token over Server-Sent Events (`text/event-stream`) using `openai/gpt-oss-120b` on Groq's OpenAI-compatible API, with syntax-highlighted markdown (`shiki` / `streamdown`) and citation chips.
- **Multi-Session Persistence:** Saves chat sessions and conversation history with JSON-serialized code citations per repository in MySQL.
- **Modern UI & Dark Mode:** Built with React 19, Tailwind CSS v4, Base UI / shadcn components, TanStack React Query, and Light/Dark/System theme switching.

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
┌─────────────────┐   REST & SSE (JSON)   ┌───┴────────────────┐      gRPC       ┌─────────────────┐
│  React 19 SPA   │ ◄───────────────────► │  Spring Boot 4.1   │ ──────────────► │   Qdrant DB     │
│ (Vite + Vercel) │   Session Cookie      │  (Render / Docker) │                 │ (Vector Store)  │
└─────────────────┘                       └───┬────────────┬───┘                 └─────────────────┘
                                              │            │
                                         JDBC │            │ HTTPS (Streaming LLM)
                                              ▼            ▼
                                      ┌──────────────┐   ┌─────────────────┐
                                      │  MySQL 8.4   │   │  Groq LPU API   │
                                      │   (Aiven)    │   │ openai/gpt-oss- │
                                      │              │   │      120b       │
                                      └──────────────┘   └─────────────────┘
```

### RAG Pipeline Flow

1. **Indexing (`IndexingService`)**
   - Fetches the GitHub repository tree recursively (`GithubApiClient`) with rate-limiting (`GitHubRateLimiter`).
   - Filters eligible text/code files up to `100 KB` (`CodeFileFilter`).
   - Prepends file headers (`// File: <path>`) and chunks content using `TokenTextSplitter` (`CodeChunker`) with `repoId`, `filePath`, `language`, and chunk index metadata.
   - Generates 1536-dimensional embeddings (`ResilientEmbeddingModel`), batch-inserts documents into Qdrant (`VECTOR_BATCH_SIZE = 32`), ensures the `repoId` keyword payload index exists, and updates progress in MySQL.

2. **Query & Streaming (`ChatService` → `CodeContextRetriever` → `ChatStreamHandler`)**
   - Saves the user prompt in MySQL (`chat_messages`).
   - Queries Qdrant for the top `8` semantically similar chunks scoped to `repoId`.
   - Builds grounded system & user prompts (`ChatPromptBuilder`) instructing the model to answer strictly from retrieved code context and cite file paths/lines.
   - Streams SSE events (`user_message`, `token`, `assistant_message`, `done`) back to the browser and persists the final assistant message with citations.

---

## Tech Stack

| Layer | Technology | Details |
| :--- | :--- | :--- |
| **Backend** | Java 17 (compiled) / Java 21 (Docker), Spring Boot 4.1.3 | WebMVC, Data JPA, Validation, Actuator, `@Async` indexing pool |
| **AI & RAG** | Spring AI 2.0.1 | `spring-ai-starter-model-openai`, `spring-ai-starter-vector-store-qdrant` |
| **LLM Inference** | Groq Cloud API | OpenAI-compatible endpoint, default model `openai/gpt-oss-120b` |
| **Security** | Spring Security 6 + OAuth2 Client | GitHub OAuth2 login, HTTP-only session cookie, AES text encryption |
| **Database** | MySQL 8.4 (`mysql-connector-j`) | Users, encrypted tokens, repositories, chat sessions, messages |
| **Vector Store** | Qdrant (`qdrant/qdrant`, `client-1.18.0`) | gRPC vector search & metadata filtering (`devpilot_code` collection) |
| **Frontend** | React 19.3, Vite 8.3, Tailwind CSS v4 | React Router v7, TanStack Query v5, Base UI, Lucide icons, Shiki, Streamdown |
| **Deployment** | Render (Docker), Vercel, Aiven, Qdrant Cloud | Production multi-cloud setup + local Docker Compose |

---

## Project Structure

```
DEVPILOT/
├── backend/
│   ├── src/main/java/devPilot/backend/
│   │   ├── config/              # AppConfig, CorsConfig, CryptoConfig, EmbeddingConfig, SecurityConfig
│   │   ├── controllers/         # AuthController, RepoController, ChatController
│   │   ├── dto/                 # Request/Response records (Chat, Repo, User, Citation, IndexStatus)
│   │   ├── entity/              # JPA entities (User, Repository, ChatSession, ChatMessage, enums)
│   │   ├── exceptions/          # GlobalExceptionHandler & custom HTTP exceptions
│   │   ├── repository/          # Spring Data JPA repositories
│   │   ├── security/            # AppUserPrincipal, CurrentUser, GithubOAuth2UserService
│   │   ├── services/
│   │   │   ├── ai/              # ChatPromptBuilder, ChatStreamHandler, CitationMapper, CodeContextRetriever, RagSettings, ResilientEmbeddingModel
│   │   │   ├── github/          # GithubApiClient, GitHubRateLimiter
│   │   │   └── indexing/        # IndexingService, CodeChunker, CodeFileFilter
│   │   └── BackendApplication.java
│   ├── src/main/resources/
│   │   └── application.properties
│   ├── Dockerfile               # Multi-stage Maven + Temurin 21 JRE image for Render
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
├── docker-compose.yml           # Local MySQL 8.4 + Qdrant containers
├── .env.example                 # Environment variable reference template
└── README.md
```

---

## REST & SSE API Reference

### Authentication (`/api/auth`)
| Method | Endpoint | Description |
| :--- | :--- | :--- |
| `GET` | `/api/auth/login-url` | Returns the GitHub OAuth2 authorization URL |
| `GET` | `/api/auth/me` | Returns the authenticated user's profile |
| `POST` | `/api/auth/logout` | Invalidates session and clears `DEVPILOT_SESSION` cookie |

### Repositories & Indexing (`/api/repos`)
| Method | Endpoint | Description |
| :--- | :--- | :--- |
| `GET` | `/api/repos?refresh=true\|false` | Lists stored repos or syncs latest repos from GitHub |
| `GET` | `/api/repos/{id}` | Gets details and indexing state for one repository |
| `POST` | `/api/repos/{id}/index` | Starts asynchronous code indexing (`202 Accepted`) |
| `GET` | `/api/repos/{id}/status` | Polls indexing progress (`filesProcessed`, `filesTotal`, `chunkCount`) |
| `POST` | `/api/repos/reset-all-indexing` | Deletes vectors for user's indexed repos and resets statuses to `PENDING` |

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
- **Docker Desktop** (for MySQL 8.4 and Qdrant)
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

Set the required variables before starting the backend (see `.env.example` for all options).  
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
| `DB_URL` | MySQL JDBC connection string | `jdbc:mysql://localhost:3307/devpilot` |
| `DB_USERNAME` | MySQL database user | `root` |
| `DB_PASSWORD` | MySQL database password | *(local default)* |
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
| `CORS_ALLOWED_ORIGINS` | Comma-separated allowed frontend origins | `http://localhost:5173` |
| `COOKIE_SAME_SITE` | Session cookie `SameSite` policy (`none` for cross-site prod, `lax` for local) | `none` |
| `COOKIE_SECURE` | Session cookie `Secure` flag (`true` for HTTPS prod, `false` for local HTTP) | `true` |
| `TOKEN_ENCRYPTOR_PASSWORD` | Password for encrypting stored GitHub OAuth tokens | *Change in production* |
| `TOKEN_ENCRYPTOR_SALT` | Hex salt for Spring Crypto encryptor | *Change in production* |

### Frontend (`client`)

| Variable | Description | Default |
| :--- | :--- | :--- |
| `VITE_API_BASE_URL` | Base URL of the Spring Boot backend | `http://localhost:8080` |

---

## Production Deployment Guide (Render + Vercel + Aiven + Qdrant Cloud)

This project is structured to deploy cleanly across managed cloud tiers:

### 1. Provision Cloud Databases
- **MySQL (Aiven):** Create a free MySQL 8.4 service, copy the host, port, username (`avnadmin`), password, and database (`defaultdb`), and build:
  ```text
  jdbc:mysql://<HOST>:<PORT>/defaultdb?sslMode=REQUIRED
  ```
- **Vector DB (Qdrant Cloud):** Create a Free Tier cluster at [cloud.qdrant.io](https://cloud.qdrant.io), generate an API key, and copy the cluster hostname (without `https://` and `:6333`).

### 2. Deploy Backend on Render
1. Create a **New Web Service** connected to your GitHub repo.
2. Configure:
   - **Root Directory:** `backend`
   - **Runtime:** `Docker` (uses `backend/Dockerfile`)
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
   - *(SPA routing is handled automatically by `client/vercel.json`)*
3. Add Environment Variable:
   - `VITE_API_BASE_URL=https://<your-backend>.onrender.com`

### 4. Update GitHub OAuth Callback URL
In [GitHub Developer Settings](https://github.com/settings/developers):
- **Homepage URL:** `https://<your-app>.vercel.app`
- **Authorization callback URL:** `https://<your-backend>.onrender.com/login/oauth2/code/github`

---

## Troubleshooting Notes

- **Cross-domain login fails with `401 Unauthorized`:** When frontend (`vercel.app`) and backend (`onrender.com`) are on different domains, browsers require `COOKIE_SAME_SITE=none`, `COOKIE_SECURE=true`, and `server.forward-headers-strategy=framework` (already configured in `application.properties`).
- **Qdrant `Index required but not found for "repoId"`:** `IndexingService` automatically creates the `Keyword` payload index for `repoId` in Qdrant, and `CodeContextRetriever` safely falls back to in-memory repository filtering if the index isn't present yet.
- **Render free-tier cold start or session loss:** When Render spins down or restarts on deploy, in-memory HTTP sessions reset — simply sign in with GitHub again.

---

## License

This project is licensed under the MIT License.
