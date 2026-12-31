# Руководство по настройке сервера для разработчиков и self-host

Минимальные требования для VPS: **1 vCPU, 512 МБ–1 ГБ ОЗУ, 20 ГБ SSD**, Linux с Docker. В работе контейнер потребляет ~120–150 МБ RAM.

### Способ 1. Быстрая установка на VPS одним скриптом (рекомендуется)

Скопируйте `deploy/setup-server.sh` в любую директорию на VPS (или скачайте напрямую) и выполните:

```bash
curl -fsSL https://raw.githubusercontent.com/3qtry/voicenote-project/master/deploy/setup-server.sh -o setup-server.sh
bash setup-server.sh
```

Если репозиторий уже клонирован на сервере:

```bash
bash deploy/setup-server.sh
```

#### Что делает `setup-server.sh`

1. **Проверяет Docker и Docker Compose v2** — если не установлены, предлагает автоустановку через `get.docker.com`.
2. **Определяет директорию проекта** — если скрипт запущен отдельно, клонирует репозиторий (по умолчанию дефолтную ветку `master`; можно переопределить через `VOICENOTE_REPO_URL` и `VOICENOTE_BRANCH`).
3. **Предлагает выбрать режим доступа (3 варианта):**
   - **`1) HTTPS с доменом (встроенный Caddy)`** — подходит для чистого VPS, где порты `80` и `443` свободны. Caddy сам получает и обновляет сертификат Let's Encrypt; сам сервер биндится локально на `127.0.0.1:<порт>`.
   - **`2) За существующим Nginx / reverse-proxy`** — автоматически предлагается по умолчанию, если порты `80`/`443` уже заняты (например, работающим Nginx, Apache или Xray). Контейнер слушает только `127.0.0.1:<свободный_порт>`, не конфликтует с текущими сервисами, а в конце скрипт выводит готовый блок `location ^~ /voicenote/ { ... }` для добавления в ваш HTTPS-конфиг Nginx.
   - **`3) HTTP по IP и порту`** — открытый порт `0.0.0.0:<порт>` для локальной сети или быстрого теста. Если порт `8080` занят, скрипт автоматически предлагает случайный свободный порт из диапазона `18000–47999` (или позволяет ввести свой кастомный).
4. **Настраивает политику регистрации и лимиты:**
   - открытая регистрация / **по инвайт-коду** (генерируется автоматически или задаётся вручную) / закрытая регистрация;
   - `AUDIO_TTL_HOURS` (по умолчанию `168` ч = 7 дней), `MAX_USER_AUDIO_BUFFER_MB` (`300` МБ), `MAX_SINGLE_AUDIO_MB` (`60` МБ);
   - автоматически генерирует криптостойкий `JWT_SECRET` и сохраняет `deploy/.env` с правами `600` (при повторном запуске `JWT_SECRET` сохраняется, чтобы не сбрасывать активные сессии).
5. **Запускает лёгкий образ без нагрузки на VPS:**
   - сначала пытается скачать готовый образ `ghcr.io/3qtry/voicenote-project/server:latest` через `docker pull` (~5–10 секунд, без Gradle и JDK на сервере);
   - если образ недоступен (или указан `VOICENOTE_BUILD_LOCAL=true`), проверяет объём `RAM + Swap` — при нехватке памяти (< 2.4 ГБ) предлагает создать 2 ГБ swap-файл `/swapfile`, чтобы исключить OOM при сборке, и компилирует Kotlin в режиме `in-process`;
   - при активном UFW предлагает открыть нужные порты.
6. **Проверяет `/api/v1/health`** и выводит готовый адрес и инвайт-код для подключения в приложении.

#### Готовый блок для существующего Nginx (режим 2)

Если на сервере уже работает Nginx с HTTPS, добавьте этот блок внутрь вашего `server { ... }` (заменив порт `8080`, если выбран другой) и выполните `nginx -t && systemctl reload nginx`:

```nginx
    location ^~ /voicenote/ {
        proxy_pass http://127.0.0.1:8080/;
        proxy_http_version 1.1;
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto https;
        client_max_body_size 70m;
        proxy_request_buffering off;
        proxy_buffering off;
        proxy_read_timeout 300s;
        proxy_send_timeout 300s;
    }
```

После этого адрес сервера для приложения будет `https://<ваш-домен>/voicenote` (корневой сайт на `/` при этом не затрагивается).

---

### Способ 2. Деплой из локально собранного архива (если GHCR недоступен, а VPS слабый)

Чтобы вообще не запускать Gradle на VPS, можно собрать дистрибутив на своём ПК за несколько секунд и передать его скрипту:

```powershell
# На ПК (Windows PowerShell)
.\gradlew.bat :server:distTar
# Скопировать server\build\distributions\server.tar на VPS, например в /tmp/server.tar
```

На VPS:

```bash
# Первичная установка:
VOICENOTE_DIST_TAR=/tmp/server.tar bash deploy/setup-server.sh

# Или обновление уже работающего сервера:
bash deploy/manage-server.sh update /tmp/server.tar
```

Скрипт распакует архив и за ~5 секунд соберёт лёгкий JRE-образ по `server/Dockerfile.runtime`.

---

### Способ 3. Локальный запуск на ПК для разработки и тестов (без Docker)

```powershell
# Windows PowerShell
.\gradlew.bat :server:run

# Linux / macOS
./gradlew :server:run
```

Сервер запустится на `http://0.0.0.0:8080` (БД SQLite и временные аудио появятся в `server/data/`). Телефон в той же локальной сети Wi-Fi может подключаться по `http://<локальный-IP-ПК>:8080`.

---

### Переменные окружения (`deploy/.env`)

| Переменная | По умолчанию | Описание |
| --- | --- | --- |
| `VOICENOTE_IMAGE` | `ghcr.io/3qtry/voicenote-project/server:latest` | Docker-образ сервера |
| `USE_PREBUILT_IMAGE` | `true` | Использовать быстрый `docker pull` при `manage-server.sh update` |
| `JWT_SECRET` | *(обязательно)* | Секрет подписи JWT (минимум 32 символа, `openssl rand -hex 32`) |
| `ENABLE_HTTPS` | `false` | Включить встроенный контейнер Caddy (`--profile https`) |
| `BIND_HOST` | `0.0.0.0` | Интерфейс на хосте (`127.0.0.1` при работе за Caddy или своим Nginx) |
| `BIND_PORT` | `8080` | Порт на хосте |
| `DOMAIN` | `sync.example.com` | Домен для Caddy (только при `ENABLE_HTTPS=true`) |
| `ALLOW_REGISTRATION` | `true` | Разрешить регистрацию новых пользователей |
| `INVITE_CODE` | *(пусто)* | Если задан — требуется при регистрации |
| `AUDIO_TTL_HOURS` | `168` | Срок хранения сжатого аудио в буфере (часы) |
| `MAX_USER_AUDIO_BUFFER_MB` | `300` | Квота активного буфера аудио на одного пользователя (МБ) |
| `MAX_SINGLE_AUDIO_MB` | `60` | Максимальный размер одного загружаемого файла (МБ) |
| `CLEANUP_INTERVAL_MINUTES` | `30` | Интервал фоновой очистки просроченных аудио и сессий |

---

### Управление запущенным сервером (`deploy/manage-server.sh`)

```bash
bash deploy/manage-server.sh status            # статус контейнеров, /api/v1/info и размер /data
bash deploy/manage-server.sh logs              # живые логи контейнера
bash deploy/manage-server.sh update            # быстро обновить готовый образ (docker pull)
bash deploy/manage-server.sh update server.tar # обновить из локального dist-архива
bash deploy/manage-server.sh backup            # резервная копия SQLite БД в deploy/backups/
bash deploy/manage-server.sh reconfigure       # изменить настройки без сброса JWT_SECRET и БД
bash deploy/manage-server.sh restart           # перезапуск (например, после правки .env)
bash deploy/manage-server.sh stop              # остановка
```

### Публикация образа в GHCR

Workflow `.github/workflows/server-image.yml` автоматически собирает и пушит образ в `ghcr.io/<owner>/<repo>/server:latest` при изменениях в `:shared` / `:server`.
