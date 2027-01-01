# The portal on your own workstation, public through zrok2

Everything runs on one Ubuntu 24.04 workstation. No page, program, file or database is on a cloud server. zrok2 only passes public HTTPS requests on to this computer.

```mermaid
flowchart LR
    U[Browser] -- HTTPS --> Z[zrok<br/>public address]
    Z -- "encrypted tunnel,<br/>opened from inside" --> G
    subgraph Workstation, only 127.0.0.1
        G[NGINX gateway<br/>8081] --> R[React website<br/>/var/www/authportal]
        G --> S[Spring Boot<br/>8080]
        S --> M[(MySQL 3306)]
        S --> K[(Course knowledge 5433)]
        S --> F[Files<br/>authportal/storage]
        W[Evaluation worker] --> S
        W --> O[Ollama 11434<br/>PaddleOCR, graphics card]
    end
```

## What the application really has

| Asked for | Found | Result |
|---|---|---|
| React at `/` | Built pages in `/var/www/authportal` | Served by the gateway |
| `/api/` to Spring Boot | Yes. Google sign-in also needs `/oauth2/authorization/` and `/login/oauth2/`, and `/health` is public | All four go to port 8080 |
| FastAPI at `/ai/`, port 8000 | **There is none.** The evaluation worker is no web server: it fetches its work from the portal | `/ai/` answers 404 |
| WebSockets | **There are none.** The page asks again every few seconds | Nothing to set up |
| Address of the API in the website | `VITE_API_BASE_URL` is empty in production: the page uses its own address | No change, no cross-origin request |

## Files

| File in `deploy/self-hosting/` | For |
|---|---|
| `rgukt-gateway.conf`, `rgukt-visitor.conf` | The NGINX gateway on `127.0.0.1:8081` |
| `rgukt-portal.service`, `start-portal` | The portal as a service of your user |
| `apparmor-rgukt-portal` | Lets that service build the sandbox for student programs |
| `zrok2-agent-rgukt.conf` | Addition to the zrok service: recovery after a power cut, and no visited addresses in its log |
| `1-install.sh` … `5-share.sh` | The installation, step by step |
| `check.sh` | Checks every kind of address |
| `rollback.sh` | Back to the state before |

The permanent start of zrok is the service `zrok2-agent.service` from the official package.

## Installation

You need a zrok account and its token. **Never write the token into a file or a command.** Step 2 asks for it and does not show it.

```bash
cd deploy/self-hosting
B=/home/cse/authportal-backups/$(date +%F)-before-selfhost   # settings and NGINX rules are saved here
sudo ./1-install.sh                          # zrok2 package, sandbox right, start program
./2-connect-zrok.sh NAME                     # asks for the token, reserves the name, shows the address
sudo ./3-gateway.sh PUBLIC_HOST OLD_PUBLIC_HOST $B
./4-portal-service.sh PUBLIC_HOST $B         # the portal is away for about 15 seconds
./5-share.sh NAME                            # public from now on
./check.sh https://PUBLIC_HOST
```

`target/portal.jar` is a link to the version that runs. For a new version, change the link and run `systemctl --user restart rgukt-portal`. Never do that while an evaluation runs: pause it first on the page with the evaluation reports, and continue it afterwards.

**Google Cloud console, by hand:** open the OAuth client of the portal and add both addresses under "Authorized redirect URIs". Without the first one, Google sign-in at the new address ends with `redirect_uri_mismatch`. Every other address where people sign in needs its own line too, exactly as the browser shows it: for the site on port 80 of this computer `http://localhost/login/oauth2/code/google`, with `http` and without a port.

```
https://PUBLIC_HOST/login/oauth2/code/google
https://PUBLIC_HOST/oauth/gmail-callback
```

## What is public and what is not

- **Public:** the website, the API with its own sign-in and roles, Google sign-in and `/health`.
- **Never public:** the addresses of the worker (`/api/analysis-worker`), `/actuator`, MySQL, the knowledge database, Ollama, the zrok console and all files that start with a dot. The first two answer 404 at the gateway, the others are not connected to it.
- The portal listens only on `127.0.0.1`. Before, everyone in the same network could reach port 8080 and so the addresses of the worker.
- The public name is fixed in NGINX, so a visitor cannot pretend another one.
- The gateway log has no address parameters and no visitor addresses. zrok itself would log every address with its parameters, also the codes of a Google sign-in. `zrok2-agent-rgukt.conf` leaves these lines out.
- **zrok can read the traffic.** The public HTTPS connection ends at zrok, as with other tunnels of this kind. From there to the workstation it is encrypted again.

## Limits of the free zrok plan

| Limit | Value | In this portal |
|---|---|---|
| Traffic | 5 GB in 24 hours. Above it, the public address is **off** until it falls below | Busiest day so far: 1.2 GB |
| Requests to the address | 7,500 in 5 minutes | Busiest 5 minutes so far: 2,533 |
| Requests from one address | 2,000 in 5 minutes | **Can be reached:** a whole campus often has one address |
| First visit | A warning page of zrok, until the account is verified with a card (free) | Visitors click once |

`awk '{b+=$(NF-2)+$(NF-1)} END {print b/1e9 " GB"}' /var/log/nginx/rgukt-gateway.access.log` shows the traffic since the log was changed at midnight. One file can have 25 MB and one request 500 MB, as before. A ZIP of a whole class can have 300 MB: load it on the workstation, not through zrok.

## After a restart of the computer

MySQL, NGINX, Docker and Ollama start with the system. The portal, the worker and zrok start as services of the user, without a sign-in (`loginctl show-user cse -p Linger` must say `yes`). The portal waits for MySQL and starts again when it stops. The zrok service waits for the network and removes its own old share first, because after a power cut the old one would keep the name occupied.

Every active administrator gets an email when the portal has started again (`RESTART_EMAIL_ENABLED=true` in `.env`). It says whether the portal was stopped normally, ended unexpectedly, or the whole computer had restarted. There is at most one email in 10 minutes; more starts are listed together in the next one. **A portal that cannot start at all sends nothing.**

```bash
systemctl --user status rgukt-portal zrok2-agent rgukt-evaluator
zrok2 agent status
journalctl --user -u zrok2-agent -n 50
```

## Test results, 31 December 2026

**With the public address of this portal, without a sign-in:**

| Test | Result |
|---|---|
| 26 kinds of addresses: pages, API, Google sign-in, blocked addresses in several spellings | All as expected |
| Real browser: notice of zrok, one click, sign-in page, protected page | Works, no script error, no failed request |
| 100 requests, 20 at once | 100 good, middle value 0.55 s, slowest 2.3 s |
| Zrok service restarted, crashed, all its programs killed | Public again after 11, 17 and 22 s |
| Portal crashed | Started again by itself |
| Ports 8080 and 8081 from the network | Closed |
| Google sign-in | Google accepts the earlier address. **The new one needs the step in the Google console** |

**With a separate portal, invented accounts, the same gateway rules and a temporary zrok address:**

| Test | Result |
|---|---|
| Sign-in, own data, teacher on a page for administrators, wrong key, upload without sign-in | 200, 200, 403, 401, 401 |
| 50 MB (2 files) up and down | 5.3 s and 5.6 s, SHA-256 the same |
| 100 MB (5 files) up and down | 10.8 s and 13.0 s, SHA-256 the same |
| ZIP with 105 MB | 10.5 s, all files right |
| 400 requests, 50 at once | 400 good, middle value 1.5 s |
| Complete v0 evaluation with report | Works (without zrok, see EVALUATOR_V0_ARCHITECTURE.md) |

**Not tested yet:** a real restart of the computer, `rollback.sh`, a real account at the new address, Google sign-in from start to end, and a whole class at the same time from one campus address. Until then, **do not call this ready for production**.

## Back to the state before

```bash
./rollback.sh BACKUP_FOLDER
```

It turns the public address and the services off and puts the settings and NGINX rules back. It touches no data. The site on port 80 and its earlier tunnel stay in place the whole time. To take the name and the computer out of your zrok account as well: `zrok2 delete name NAME` and `zrok2 disable`.
