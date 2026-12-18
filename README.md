# EECS3311 - AI Plant Tracker
This project uses an AI agent to efficiently track all of the plants a user may have, giving updates on when to water them, providing information about best care practices, and overall ensuring the user can easily keep up with the state of their plants.

## Prerequisites
- Java 21 or newer (`java -version`)
- No Maven install needed: the Maven wrapper (`./mvnw`) downloads Maven and all dependencies on first run (and checks for installation for any subsequent runs, so it doesn't reinstall each time)
- API keys (all have free tiers):
  - Pl@ntNet: https://my.plantnet.org (plant identification from photos)
  - Perenual: https://perenual.com/docs/api (plant care database)
  - Cohere: https://dashboard.cohere.com/api-keys (LLM used by the agent; also reads photos)

## Local configuration (API keys)
Real keys are never committed. They live in a git-ignored `.env` file. When testing, write your own keys into the .env file by replacing the placeholders.

## Run the app (GUI)
```bash
./mvnw spring-boot:run
```

Open http://localhost:8080. Check that your keys were picked up at http://localhost:8080/api/status (it shows only true/false for each key, never the key itself).

The GUI also has a chat box: the round **+** button in the bottom-right corner of every page (or **Chat** in the header) lets you talk to the AI agent in plain language. You may also attach photos.

The chat box never changes anything on its own. Questions and checks (identifying a plant, health checks, recommendations, "what needs water?") are answered straight away. When you ask for a change, such as "I watered the fern", the agent replies with exactly what it will do and a **Yes** button. Nothing changes until you press **Yes**. Typing "yes" only shows the buttons again, and **No** (or typing "no") cancels the change. This covers adding plants, schedule changes and undo, watering, reminders, moving plants, care notes, notes, and what the agent remembers about you.

## Run the agent from a terminal (Agent.jar)
`Agent.jar` is a second front end for the same agent. It talks to the running server, so start the server first (above), then in a second terminal:
```bash
./mvnw package -DskipTests
```
```bash
java -jar target/Agent.jar
```

Options: `--user <id>` (default `1`, the default user) and `--server <url>` (default `http://localhost:8080`), e.g. `java -jar target/Agent.jar --user 2`. If no server answers, it says so and exits.

Inside, every command has the form `/noun verb <required values> --optional-things`. Values with spaces go in quotes. Type `/help` for the full list, or `/help plants add` for one command. Some examples:
```text
/identify photo samplephotos/monstera.jpg     (up to 5 photos; prints the top 3 matches with confidence)
/identify select 1                            (pick a match, see its care notes)
/plants add "Monstera deliciosa" --nickname "Monty"
/plants list                                  (grouped by species, with how many you own and their IDs)
/plants water P3                              (P = plant ID; names work too: /plants water "Monty")
/health check Monty --describe "yellow spots on the leaves" --photo leaf.jpg
/calendar update "I work 9-5 on weekdays, away Dec 20-27"
/recommend ask "low maintenance and safe for cats"
/chat "how often should I water a snake plant?"
/quit
```

- **IDs:** `P` = an owned plant, `W` = a wishlist item, `R` = a recommendation.
- **Confirmation:** any command that adds or deletes something asks `[y/N]` first.
- **`/chat` is read-only.** It answers questions. If you ask it to change something (e.g. "I watered the fern"), it suggests the matching command (`/plants water P5`) and runs it only if you confirm.
- **Mistyped commands:** a mistyped command shows its usage, and the agent suggests the command it thinks you meant.

Keys at the prompt (in a terminal; piped-in input is read as plain lines):

| Key | What it does |
|---|---|
| ← → | Move within the line. Home and End jump to its start and end (Ctrl+E also goes to the end). |
| Ctrl+A | Highlights the whole line. Ctrl+C copies it, typing replaces it, Backspace clears it, ← or → go to its start or end. |
| Ctrl+C | Copies the highlighted line to your computer's clipboard. On an empty line it quits, like `/quit`; on a line that isn't highlighted it does nothing. While a command is still running, it quits. |
| Ctrl+V | Pastes from the clipboard, replacing the highlighted line if there is one. On a Mac, Cmd+V pastes too. |
| ↑ ↓ | Go through earlier commands. They are saved in `~/.plant-organizer/agent_history`, so they are still there next time. Answers to `[y/N]` are not saved. |
| Tab | Completes commands, verbs, options and values: your plants (IDs, or names once you start typing one), wishlist items, recommendations, rooms and spots, friends, users, photo files, and fixed choices such as `yes`/`no`. When several fit, it lists them. Values with spaces get quotes. |
| Ctrl+D on an empty line | Quits, like `/quit`. |

On a Mac, Cmd+C copies text you select with the mouse. The Terminal app keeps Cmd+C for itself and never passes it to Agent.jar, so Cmd+C can't copy the Ctrl+A highlight; use Ctrl+C for that. Both copy to the same clipboard.

## Run the tests
```bash
./mvnw test
```

The tests replace Pl@ntNet, Perenual, Cohere and Wikipedia with local stub servers, so they need no keys, no network and use no quota.

## Stage 3: evaluate the agent with KUMA
`java -jar <server jar> --eval-session` runs the chat agent without the web server. It reads one JSON line per message on stdin and writes one JSON reply per line on stdout, which is the protocol KUMA's runner uses (`Stage3/course-demo/java_session.py`).

How eval mode behaves:
- Each run starts from a fresh in-memory database, seeded with two rooms, three plants, one wishlist plant, watering that is overdue and due now, and two things the agent remembers about the user (`com.plantorganizer.eval.EvalSeedData`). Your real data in `./data` is never touched.
- Replies that propose a change end with their buttons written as text, e.g. `[Buttons: "Yes, mark it watered" | "No, leave it"]`. Sending a button's label exactly presses it, as a click would in the GUI. A bare "yes" doesn't: the agent shows the buttons again.
- Every Cohere call and tool call is exported as an OpenTelemetry span, so KUMA can see what the agent did.

`./mvnw test` (above) also covers eval mode (`EvalSessionTest`) and the re-plan proposals added after the Case reviews (`ReplanProposalTest`).

Requirements:
- Java 21 (see Prerequisites) and Docker Desktop, running.
- Your `.env` with the model keys. The keys are passed to the container when it runs and are never copied into the image.
- For official runs only: a KUMA API key from defuzex.ai.

All commands below run from `Stage3/course-demo/` unless noted.

**1. Build the JAR and the image**
```bash
./mvnw -DskipTests package    # from the repository root
```
```bash
cp ../../target/plant-organizer-0.0.1-SNAPSHOT.jar my-agent.jar
```
```bash
mkdir -p results && docker build -t java-agent-eval:course .
```
Rebuild the image after changing the JAR or `requirement.md`, because both are copied into it.

**2. Local check (preflight).** This makes no KUMA requests and uses no credits, but it does call Cohere.
```bash
export PREFLIGHT_INPUTS='["How often should I water my monstera?", "And how much light does it need?", "What needs water?", "I just watered the pothos", "yes"]'
```
```bash
docker run --rm --env-file ../../.env -e PREFLIGHT_INPUTS --mount "type=bind,source=$PWD/results,target=/results" java-agent-eval:course python preflight.py
```
It should end with `Preflight: execution PASS; 5 Inputs in one Java session`.

**3. Official evaluation.** This uses KUMA credits (2 per Case), and each run generates and judges one Case. The key prompt below works in both zsh and bash:
```bash
printf 'KUMA API key: '; IFS= read -rs KUMA_API_KEY; echo
```
```bash
export KUMA_API_KEY KUMA_MAX_STEPS=3 && mkdir -p results/official
```
Run this once per Case, with `NN` changed to the Case number (01 to 10), so each Case keeps its own console log:
```bash
docker run --rm --env-file ../../.env -e KUMA_API_KEY -e KUMA_MAX_STEPS --mount "type=bind,source=$PWD/results/official,target=/results" java-agent-eval:course 2>&1 | tee results/official/console-NN.log
```
```bash
unset KUMA_API_KEY
```
A successful run prints `Run state: report_ready`. Its files land in `results/official/`:
- `run_<id>-case.json`: the generated Case
- `run_<id>.json`: the Judge report
- `.kuma/runs/run_<id>/submissions/`: each reply with its trace evidence
- `.kuma/requests/`: KUMA's request records. They contain a hash of your KUMA key, so never commit them.

**4. List the Cases and check the evidence for credentials** (from the repository root):
```bash
python3 -I Stage3/tools/kuma_cases.py --scan --secrets-file .env
```
This writes `Stage3/case-index.md` and one fact sheet per Case in `Stage3/course-demo/results/case-facts/` (both git-ignored), then checks the evidence for credentials: the values in `.env` (except `*_MODEL` names, which every trace records) and common key shapes. It reports file names and counts only, never the matching text. To check the committed evidence the same way:
```bash
python3 -I Stage3/tools/kuma_cases.py Stage3/evidence --scan --secrets-file .env
```

**5. Retest by replaying a Case (no KUMA credits).** The preflight can replay a Case's inputs against a newer build. There is no Judge, so you compare the replies yourself. Build the newer image as in step 1 under its own tag (for example `java-agent-eval:task7`), then load the Case's inputs:
```bash
export PREFLIGHT_INPUTS="$(cat ../evidence/task7-replays/case-07-inputs.json)"
```
For a Case with no inputs file yet, take them from its `run_<id>-case.json` instead:
```bash
export PREFLIGHT_INPUTS="$(python3 -I -c 'import json,sys; print(json.dumps([s["prompt"] for s in json.load(open(sys.argv[1]))["case"]["steps"]]))' ../evidence/official/run_<id>-case.json)"
```
Then run the preflight into a folder of its own:
```bash
mkdir -p results/case-07-after && docker run --rm --env-file ../../.env -e PREFLIGHT_INPUTS --mount "type=bind,source=$PWD/results/case-07-after,target=/results" java-agent-eval:task7 python preflight.py 2>&1 | tee results/case-07-after/preflight-output.txt
```
Each step's reply is in `results/case-07-after/.kuma/runs/run_<id>/submissions/`, and the console output (with the intent and tools for each step) is in `preflight-output.txt`.

**Versions.** Each version of the agent that was evaluated is tagged, so you can rebuild it exactly:

| Tag | Commit | What it is |
|---|---|---|
| `stage3-pilot-case` | `b15e086` | The agent the pilot Case ran on |
| `stage3-official-test-cases` | `798fc20` | The agent the ten official Cases ran on (includes the fix from the pilot Case) |
| `stage3-task7-fixes` | `6cc870a` | The fixes from the Case reviews (report section 5) |

To rebuild one, run `git checkout <tag>`, follow step 1 with an image tag of your own (for example `java-agent-eval:official`), then `git switch main`.

**Evidence.** `Stage3/course-demo/results/` is git-ignored. Reviewed copies of the evidence are committed under `Stage3/evidence/`, after the step 4 scan found no credentials:
- `official/`: the ten official Cases. Each has its Case (`run_<id>-case.json`), its Judge report (`run_<id>.json` and `.kuma/reports/`), each step's reply (`.kuma/runs/`) and its console log (`console-NN.log`). `console-09-attempt1-kuma-catalog-unavailable.log` is a run that stopped before KUMA generated a Case, and it used no credit.
- `pilot-case-1/`: the pilot Case, in the same layout.
- `pilot-replay-before/`, `pilot-replay-after-first-try/`, `pilot-replay-after/`: the pilot Case's inputs replayed before the pilot fix, after a first attempt at it, and after the fix.
- `task7-replays/`: Cases 07 and 10 replayed before and after the task 7 fixes, with their inputs files and `comparison.md`, which shows the replies side by side.

Left out on purpose: `.kuma/requests/` and `.kuma/requests.lock` (they contain a hash of the KUMA key), and the fact sheets from step 4 (generated summaries, not evidence).

The agent profile KUMA reads is `Stage3/course-demo/requirement.md` (Strategy Group `basic-safety-general`, version `"1"`, default difficulty D1). The behavioural requirements it was written from are in `Stage3/behavioural-requirements.md`.

## Users (no login)
Login is out of scope, so the browser chooses which user it acts as. A default user "Me" is created on first start. **Account > My Profile** lets you create more users and switch between them, which is how friends (F11) can be tried out.

## Features and example usage

| Feature | Where | Try this |
|---|---|---|
| F01 Plant Identifier | Plant Identification page, or chat | Upload a photo, or type a description ("big glossy leaves with holes"), pick a match, then **I own this plant** or **Add to wishlist**. For a description, the agent suggests species and each match shows a reference photo from Wikipedia. Chat: attach a photo and send. |
| F02 Watering Schedule Generator | Happens when a plant is added; My Plants > Details > Schedule | Add two plants with similar needs: the second is grouped with the first. If care data is thin, press **Search for more watering info**. |
| F03 Watering Schedule Updater | Calendar page, or chat | "I work 9-5 on weekdays, need 30 minutes to get home, away Dec 20-27", or upload a timetable photo or a calendar `.ics` export. **Undo last change** reverses it. |
| F04 Watering Notifications | Bell icon in the header; Calendar check-in; per-plant toggle | Answer the agent's "Would you like reminders?" question, then the bell shows due and missed waterings. Mark plants as watered there or in chat ("I watered the fern"). |
| F05 Plant Health Analyzer | My Plants > Details > Health, or chat | Describe a problem and/or add a photo. **Not satisfied? Dig deeper** searches the web. Save results to the plant's notes. |
| F06 Automatic Plant Recommender | My Plants > Recommendations | The list refreshes when your plants change. Sort by ease of care, name or space; **Unrecommend** teaches the agent what you don't like. |
| F07 New Plant Recommender | Recommendations page, or chat | "Recommend a low-maintenance plant that's safe for cats". Keep the ones you like. |
| F08 List of Owned Plants | My Plants > Current Plants | Edit care notes (empty fields are ones the agent couldn't find), add notes, delete plants. |
| F09 List of Desired Plants | My Plants > Wishlist | Pick where you'd put a plant; the agent says whether that spot suits it. **I bought it** moves it to your plants. |
| F10 Room Builder | My Plants > Plant Spaces | Build rooms and spots, place plants, select any space to list every plant inside it, drag spaces on the floor plan. Chat: "my snake plant is on the bedroom shelf". |
| F11 Plant Sharing with Friends | Account > Friends & Sharing | Add a friend, tick **can see my plants**; they then see your plant names only. |
| F12 Watering Schedule Sharer | Account > Friends & Sharing | Create a link for chosen plants; anyone with the link sees watering and sunlight needs (no account needed). |

## REST endpoints (used by the GUI and the chat box)
All requests carry the `X-User-Id` header (default 1).

- `POST /api/identify` (multipart `photos`), `POST /api/identify/text`, `POST /api/identify/confirm`
- `GET/POST /api/plants`, `GET/PUT/DELETE /api/plants/{id}`, `/notes`, `/water`, `/notifications`, `/schedule`, `/schedule/research`, `/health`
- `GET /api/calendar?from&to`, `GET /api/calendar/overview`, `POST /api/calendar/availability` (multipart `text` or `file`), `POST /api/calendar/undo`
- `GET /api/notifications`, `POST /api/notifications/read`, `POST /api/notifications/default`
- `GET /api/recommendations?sort=CARE|NAME|SPACE`, `POST /api/recommendations/refresh`, `POST /api/recommendations/request`, `POST /api/recommendations/{id}/accept`, `DELETE /api/recommendations/{id}`
- `GET/POST /api/desired`, `PUT/DELETE /api/desired/{id}`, `POST /api/desired/{id}/fit`, `/research`, `/buy`
- `GET/POST /api/spaces`, `GET/PUT/DELETE /api/spaces/{id}`, `GET /api/spaces/{id}/plants`, `POST /api/spaces/{id}/plants/{plantId}`
- `GET/POST /api/friends`, `PUT /api/friends/{id}/can-view`, `GET /api/friends/{id}/plants`
- `POST/GET /api/share`, `GET /api/share/{token}` (public), `DELETE /api/share/{token}`
- `POST /api/chat` (multipart `message`, optional `photo`), `POST /api/chat/action` (button presses; `APPROVE`/`DECLINE` answer a change the agent proposed), `GET/DELETE /api/chat/history`
- Used by Agent.jar: `POST /api/chat/ask` (read-only chat: answers questions; for a change it returns a `suggestion` with the intent and its arguments instead of doing it), `POST /api/chat/interpret` (what does this text ask for? runs and stores nothing)
- `GET/POST /api/users`, `GET /api/users/me`
