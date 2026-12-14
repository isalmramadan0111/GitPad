<p align="center">
  <img src="./frontend/src/logogitpad.png" alt="GitPad Logo" width="110" />
</p>

<h1 align="center">GitPad</h1>

<p align="center">
  <strong>A local-first, self-hosted Git &amp; GitHub Control Center that replaces repetitive terminal commands with a fast, tactile, dark-mode web UI.</strong>
</p>

---

## What is GitPad?

**GitPad** is a local desktop & web control center built with **Java 21 / Spring Boot** and **React / Tailwind CSS**. It connects your GitHub account with your local project folders so you can clone, commit, push, pull, switch branches, manage stashes, create new repositories, and inspect/revert commit history from one clean GitHub-Dark interface.

All Git commands run natively on your machine (`ProcessBuilder`), and your configuration is stored locally in `~/.gitpad/config.json`.

---

## Key Features

- **Workspace & GitHub Sync:** Automatically fetches your GitHub repositories and matches them with local clones in your workspace (scanning up to 2 levels deep plus custom linked folders), showing `Synced`, `Uncommitted changes`, and `Remote Only` status.
- **Tactile Git Action Deck:** One-click **Quick Push** (`git add -A`, commit, push), **Pull Latest**, **Pull All** (batch update all local repos), **Git Status**, and **Clone to Workspace**.
- **Commit Box with Shortcuts:** Prefix chips (`feat:`, `fix:`, `refactor:`, `ui:`) and `Ctrl + Enter` to commit & push immediately.
- **Create & Publish New Repos (`+ New Repo`):** Create a public or private GitHub repository from the UI, pick an existing folder or create one via the native **Browse...** folder picker, initialize Git, and push `main` automatically.
- **Branch Management:** Instant branch dropdown switcher and inline **New Branch** (`git checkout -b`) creator.
- **Recent Versions & History Tools:** View commit timeline, search commit logs, **Squash** recent commits, or safely **Revert** (`git revert --no-edit`) any commit.
- **Named Stashes Manager:** Save, apply, and drop named Git stashes without memorizing stash indexes.
- **Developer Quick Tools:** Open any local repo directly in **VS Code**, **IntelliJ IDEA**, **Terminal**, or **File Explorer**, plus a live **Dev Ports** inspector/killer and a draggable, collapsible **Terminal Output** console.
- **Conflict-Free Desktop Experience:** Runs on port `45678` with automatic fallback to any free port, opens your browser on startup, and includes a **Quit** button to shut down the background server cleanly.

---

## How to Run GitPad

### Option 1: Portable Windows Release (No Java or Node.js Required)

1. Download **`GitPad-Windows-x64.zip`** from the repository's **Releases** page and extract it anywhere (e.g. `C:\GitPad`).
2. Double-click **`Start-GitPad.bat`** (or run **`Create-Desktop-Shortcut.bat`** once to place a **GitPad** icon on your Desktop).
3. GitPad starts silently in the background and opens `http://localhost:45678` in your default browser.
4. When finished, click **Quit** (top-right) to stop the background server.

---

### Option 2: Clone & Run from Source (Developers)

#### Prerequisites
- **Java 21+** (JDK)
- **Node.js 18+** & **npm**
- **Git** installed and available in `PATH`

#### 1. Clone the repository
```bash
git clone https://github.com/isalmramadan0111/GitPad.git
cd GitPad
```

#### 2. Start the Backend (Spring Boot — port `45678`)
```powershell
cd backend/backend
.\mvnw.cmd spring-boot:run
```
*(On macOS/Linux, run `./mvnw spring-boot:run`.)*

#### 3. Start the Frontend (React + Vite — port `5173`)
In a second terminal:
```powershell
cd frontend
npm install
npm run dev
```

Open `http://localhost:5173` in your browser (Vite automatically proxies `/api` requests to the backend on `45678`), or open the port opened automatically by the backend.

---

### Option 3: Build Your Own Portable Windows Package

Run the automated build script from the project root:

```powershell
powershell -ExecutionPolicy Bypass -File .\build-windows.ps1
```

This script will:
1. Build the React production bundle (`frontend/dist`).
2. Copy the static bundle into `backend/backend/src/main/resources/static/`.
3. Package the Spring Boot fat JAR (`backend/backend/target/*.jar`).
4. Generate a self-contained JRE via `jlink`, create `Start-GitPad.bat` & `Create-Desktop-Shortcut.bat`, and output `dist-windows/GitPad-Windows-x64.zip`.

*(Cross-platform users on macOS/Linux can also run the packaged JAR directly with `java -jar app/gitpad.jar`.)*

---

## First-Time Setup in the UI

1. Open **Settings** (opens automatically on first launch).
2. Authenticate using either:
   - **GitHub Personal Access Token (Classic)** with `repo` and `read:user` scopes *(recommended for local use)*, **or**
   - **GitHub OAuth** (requires setting `GITHUB_CLIENT_ID` and `GITHUB_CLIENT_SECRET` environment variables on the backend).
3. Select your **Local Workspace Path** (e.g., `C:\projects`) using the **Browse...** button.
4. Click **Save & Sync** to load and match your repositories.

---

## Project Structure

```text
gitpad/
├── backend/backend/          # Java 21 / Spring Boot 4.2 REST API & Git executor
├── frontend/                 # React 18 + Vite + Tailwind CSS dark-mode UI
├── build-windows.ps1         # Automated Windows portable bundle & ZIP builder
├── gitpad.ico                # Application icon for Windows shortcuts
└── README.md
```

---

## Tech Stack

- **Backend:** Java 21, Spring Boot 4.2, Maven, Lombok, Jackson, Swing (`JFileChooser`)
- **Frontend:** React 18, Vite, Tailwind CSS, Axios, Lucide React, React Hot Toast
- **Packaging:** OpenJDK `jlink` portable runtime (`javaw.exe`)
