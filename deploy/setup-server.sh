#!/usr/bin/env bash
set -euo pipefail

# ==============================================================================
# VoiceNote Sync Server — интерактивный установщик и конфигуратор для Linux VPS
#
# Быстрый запуск на любом VPS (тянет готовый лёгкий JRE-образ ~120 МБ без сборки):
#   bash setup-server.sh
#
# Опциональные переменные окружения:
#   VOICENOTE_IMAGE=ghcr.io/3qtry/voicenote-project/server:latest  # готовый Docker-образ
#   VOICENOTE_DIST_TAR=/tmp/server-dist.tar.gz                     # сборка лёгкого образа из локального dist-архива
#   VOICENOTE_BUILD_LOCAL=true                                     # принудительно собрать из исходников на VPS
#   VOICENOTE_REPO_URL=... / VOICENOTE_BRANCH=...                  # свой форк / ветка
# ==============================================================================

REPO_URL="${VOICENOTE_REPO_URL:-https://github.com/3qtry/voicenote-project.git}"
REPO_BRANCH="${VOICENOTE_BRANCH:-}"
DEFAULT_PREBUILT_IMAGE="${VOICENOTE_IMAGE:-ghcr.io/3qtry/voicenote-project/server:latest}"
DIST_TAR_PATH="${VOICENOTE_DIST_TAR:-}"
FORCE_LOCAL_BUILD="${VOICENOTE_BUILD_LOCAL:-false}"

if [[ -t 1 ]]; then
    C_BOLD="\033[1m"
    C_GREEN="\033[32m"
    C_YELLOW="\033[33m"
    C_RED="\033[31m"
    C_CYAN="\033[36m"
    C_RESET="\033[0m"
else
    C_BOLD="" C_GREEN="" C_YELLOW="" C_RED="" C_CYAN="" C_RESET=""
fi

info()  { printf "${C_CYAN}[INFO]${C_RESET} %s\n" "$*"; }
ok()    { printf "${C_GREEN}[OK]${C_RESET}   %s\n" "$*"; }
warn()  { printf "${C_YELLOW}[WARN]${C_RESET} %s\n" "$*"; }
err()   { printf "${C_RED}[ERR]${C_RESET}  %s\n" "$*" >&2; }

SUDO=""
if [[ "${EUID:-$(id -u)}" -ne 0 ]] && command -v sudo >/dev/null 2>&1; then
    SUDO="sudo"
fi

DOCKER_CMD=()

detect_docker() {
    if ! command -v docker >/dev/null 2>&1; then
        return 1
    fi
    if docker info >/dev/null 2>&1; then
        DOCKER_CMD=(docker)
        return 0
    fi
    if [[ -n "$SUDO" ]] && $SUDO docker info >/dev/null 2>&1; then
        DOCKER_CMD=($SUDO docker)
        return 0
    fi
    return 1
}

install_docker_if_needed() {
    if detect_docker && "${DOCKER_CMD[@]}" compose version >/dev/null 2>&1; then
        ok "Docker и Docker Compose обнаружены"
        return 0
    fi

    warn "Docker или плагин Docker Compose v2 не найден (или демон не запущен)."
    if [[ "$(uname -s)" != "Linux" ]]; then
        err "Автоустановка поддерживается только на Linux. Установите Docker Desktop вручную и повторите запуск."
        exit 1
    fi

    read -r -p "Установить Docker автоматически через get.docker.com? [Y/n]: " answer
    answer="${answer:-Y}"
    if [[ ! "$answer" =~ ^[Yy]$ ]]; then
        err "Установите Docker и Docker Compose v2 вручную, затем запустите скрипт повторно."
        exit 1
    fi

    if ! command -v curl >/dev/null 2>&1; then
        info "Устанавливаю curl..."
        if command -v apt-get >/dev/null 2>&1; then
            $SUDO apt-get update -qq && $SUDO apt-get install -y -qq curl
        elif command -v dnf >/dev/null 2>&1; then
            $SUDO dnf install -y -q curl
        elif command -v yum >/dev/null 2>&1; then
            $SUDO yum install -y -q curl
        else
            err "Не удалось автоматически установить curl — установите его вручную."
            exit 1
        fi
    fi

    info "Устанавливаю Docker..."
    curl -fsSL https://get.docker.com | $SUDO sh
    if command -v systemctl >/dev/null 2>&1; then
        $SUDO systemctl enable --now docker || true
    fi
    if [[ "${EUID:-$(id -u)}" -ne 0 ]]; then
        $SUDO usermod -aG docker "$USER" 2>/dev/null || true
    fi

    if ! detect_docker || ! "${DOCKER_CMD[@]}" compose version >/dev/null 2>&1; then
        err "Docker установлен, но не отвечает. Проверьте службу docker и повторите запуск."
        exit 1
    fi
    ok "Docker успешно установлен и запущен"
}

ensure_git() {
    if command -v git >/dev/null 2>&1; then
        return 0
    fi
    warn "Утилита git не найдена."
    if command -v apt-get >/dev/null 2>&1; then
        info "Устанавливаю git..."
        $SUDO apt-get update -qq && $SUDO apt-get install -y -qq git
    elif command -v dnf >/dev/null 2>&1; then
        $SUDO dnf install -y -q git
    elif command -v yum >/dev/null 2>&1; then
        $SUDO yum install -y -q git
    else
        err "Установите git вручную и повторите запуск."
        exit 1
    fi
}

generate_hex_secret() {
    local bytes="${1:-32}"
    if command -v openssl >/dev/null 2>&1; then
        openssl rand -hex "$bytes"
    elif [[ -r /dev/urandom ]]; then
        od -An -tx1 -N "$bytes" /dev/urandom | tr -d ' \n'
    else
        date +%s%N | sha256sum | cut -c1-64
    fi
}

read_env_value() {
    local file="$1"
    local key="$2"
    if [[ -f "$file" ]]; then
        grep -E "^${key}=" "$file" | tail -n 1 | cut -d'=' -f2- | tr -d '\r' || true
    fi
}

prompt_default() {
    local prompt_text="$1"
    local default_val="$2"
    local out_var="$3"
    local input=""
    if [[ -n "$default_val" ]]; then
        read -r -p "${prompt_text} [${default_val}]: " input
        printf -v "$out_var" '%s' "${input:-$default_val}"
    else
        read -r -p "${prompt_text}: " input
        printf -v "$out_var" '%s' "$input"
    fi
}

validate_positive_int() {
    [[ "$1" =~ ^[0-9]+$ ]] && [[ "$1" -ge 1 ]]
}

is_container_running() {
    local name="$1"
    "${DOCKER_CMD[@]}" ps --format '{{.Names}}' 2>/dev/null | grep -Fxq "$name"
}

is_port_busy() {
    local port="$1"
    if command -v ss >/dev/null 2>&1; then
        ss -H -ltn 2>/dev/null | awk '{print $4}' | grep -Eq "(:|\\])${port}$"
        return $?
    fi
    if command -v netstat >/dev/null 2>&1; then
        netstat -ltn 2>/dev/null | awk '{print $4}' | grep -Eq "(:|\\])${port}$"
        return $?
    fi
    if command -v lsof >/dev/null 2>&1; then
        lsof -iTCP:"$port" -sTCP:LISTEN -t >/dev/null 2>&1
        return $?
    fi
    return 1
}

is_port_available_for_voicenote() {
    local port="$1"
    local existing_own_port="${2:-}"
    if ! is_port_busy "$port"; then
        return 0
    fi
    if [[ -n "$existing_own_port" && "$port" == "$existing_own_port" ]] && is_container_running "voicenote-server"; then
        return 0
    fi
    return 1
}

find_random_free_port() {
    local candidate=""
    local attempt=0
    while [[ "$attempt" -lt 40 ]]; do
        candidate=$(( 18000 + (RANDOM % 30000) ))
        if ! is_port_busy "$candidate"; then
            printf '%s' "$candidate"
            return 0
        fi
        attempt=$((attempt + 1))
    done
    for candidate in $(seq 18080 18200); do
        if ! is_port_busy "$candidate"; then
            printf '%s' "$candidate"
            return 0
        fi
    done
    printf '18080'
}

prompt_host_port() {
    local label="$1"
    local preferred="$2"
    local own_port="$3"
    local out_var="$4"

    local suggested="$preferred"
    if ! is_port_available_for_voicenote "$suggested" "$own_port"; then
        suggested="$(find_random_free_port)"
        warn "Порт ${preferred} уже занят другим сервисом — предлагаю свободный порт ${suggested}."
    fi

    local chosen=""
    while true; do
        prompt_default "$label" "$suggested" chosen
        if ! validate_positive_int "$chosen" || [[ "$chosen" -gt 65535 ]]; then
            warn "Введите число от 1 до 65535."
            continue
        fi
        if is_port_available_for_voicenote "$chosen" "$own_port"; then
            printf -v "$out_var" '%s' "$chosen"
            return 0
        fi
        local alt
        alt="$(find_random_free_port)"
        warn "Порт ${chosen} уже занят. Вы можете ввести другой порт или использовать свободный ${alt}."
        suggested="$alt"
    done
}

detect_public_ip() {
    local ip=""
    if command -v curl >/dev/null 2>&1; then
        ip="$(curl -fsS --max-time 3 https://api.ipify.org 2>/dev/null || true)"
    fi
    if [[ -z "$ip" ]] && command -v hostname >/dev/null 2>&1; then
        ip="$(hostname -I 2>/dev/null | awk '{print $1}' || true)"
    fi
    printf '%s' "${ip:-<IP-ВАШЕГО-СЕРВЕРА>}"
}

ensure_swap_before_local_build() {
    [[ -r /proc/meminfo ]] || return 0
    local mem_kb swap_kb total_mb
    mem_kb="$(awk '/^MemTotal:/ {print $2}' /proc/meminfo)"
    swap_kb="$(awk '/^SwapTotal:/ {print $2}' /proc/meminfo)"
    total_mb=$(( (mem_kb + swap_kb) / 1024 ))

    if [[ "$total_mb" -ge 2400 ]]; then
        return 0
    fi

    warn "На сервере мало памяти (RAM+Swap = ${total_mb} МБ). Локальная сборка Gradle без swap может вызвать OOM Killer."
    if [[ -f /swapfile ]]; then
        warn "Файл /swapfile уже существует — проверьте swapon -s перед сборкой."
        return 0
    fi

    read -r -p "Создать swap-файл 2 ГБ (/swapfile) для безопасной сборки? [Y/n]: " make_swap
    make_swap="${make_swap:-Y}"
    if [[ ! "$make_swap" =~ ^[Yy]$ ]]; then
        warn "Продолжаю без swap. Если сборка упадёт по памяти, соберите дистрибутив на ПК (./gradlew :server:distTar) и передайте через VOICENOTE_DIST_TAR."
        return 0
    fi

    info "Создаю 2 ГБ swap-файл /swapfile..."
    if $SUDO fallocate -l 2G /swapfile 2>/dev/null || $SUDO dd if=/dev/zero of=/swapfile bs=1M count=2048 status=progress; then
        $SUDO chmod 600 /swapfile
        $SUDO mkswap /swapfile >/dev/null
        $SUDO swapon /swapfile
        if ! grep -q '^/swapfile ' /etc/fstab 2>/dev/null; then
            echo '/swapfile none swap sw 0 0' | $SUDO tee -a /etc/fstab >/dev/null
        fi
        ok "Swap 2 ГБ активирован"
    else
        warn "Не удалось создать /swapfile (возможно, ограничение контейнера OpenVZ/LXC)."
    fi
}

build_runtime_image_from_tar() {
    local tar_file="$1"
    local project_dir="$2"
    local target_tag="$3"

    if [[ ! -f "$tar_file" ]]; then
        err "Архив дистрибутива не найден: ${tar_file}"
        exit 1
    fi

    local stage_dir="${project_dir}/deploy/prebuilt"
    rm -rf "$stage_dir"
    mkdir -p "${stage_dir}/extract" "${stage_dir}/dist"

    info "Распаковываю дистрибутив ${tar_file}..."
    tar -xf "$tar_file" -C "${stage_dir}/extract"

    local bin_server_path=""
    bin_server_path="$(find "${stage_dir}/extract" -maxdepth 3 -type f -path '*/bin/server' | head -n 1 || true)"
    if [[ -z "$bin_server_path" ]]; then
        err "В архиве не найден файл bin/server. Соберите архив командой ./gradlew :server:distTar"
        rm -rf "$stage_dir"
        exit 1
    fi

    local dist_root
    dist_root="$(cd "$(dirname "$bin_server_path")/.." && pwd)"
    cp -a "${dist_root}/." "${stage_dir}/dist/"
    rm -rf "${stage_dir}/extract"

    info "Собираю лёгкий JRE-образ ${target_tag} (без Gradle/JDK)..."
    "${DOCKER_CMD[@]}" build \
        -f "${project_dir}/server/Dockerfile.runtime" \
        --build-arg "DIST_DIR=deploy/prebuilt/dist" \
        -t "$target_tag" \
        "$project_dir"

    rm -rf "${stage_dir}/dist"
    ok "Лёгкий образ ${target_tag} собран"
}

resolve_project_dir() {
    local script_dir=""
    script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

    if [[ -f "$script_dir/docker-compose.yml" && -f "$script_dir/../server/Dockerfile" ]]; then
        PROJECT_DIR="$(cd "$script_dir/.." && pwd)"
        ok "Обнаружен локальный репозиторий: $PROJECT_DIR"
        return 0
    fi

    ensure_git
    local default_dir="/opt/voicenote"
    if [[ "${EUID:-$(id -u)}" -ne 0 && ! -w /opt ]]; then
        default_dir="$HOME/voicenote"
    fi

    prompt_default "Директория для установки сервера VoiceNote" "$default_dir" PROJECT_DIR

    if [[ -d "$PROJECT_DIR/.git" ]]; then
        if [[ -n "$REPO_BRANCH" ]]; then
            info "Директория уже содержит git-репозиторий — обновляю ветку ${REPO_BRANCH}..."
            git -C "$PROJECT_DIR" fetch --depth 1 origin "$REPO_BRANCH"
            git -C "$PROJECT_DIR" checkout "$REPO_BRANCH"
            git -C "$PROJECT_DIR" -c core.fileMode=false pull --ff-only origin "$REPO_BRANCH"
        else
            info "Директория уже содержит git-репозиторий — обновляю текущую ветку..."
            git -C "$PROJECT_DIR" -c core.fileMode=false pull --ff-only
        fi
    elif [[ -d "$PROJECT_DIR" && -f "$PROJECT_DIR/deploy/docker-compose.yml" ]]; then
        ok "Использую существующую директорию: $PROJECT_DIR"
    else
        if [[ ! -w "$(dirname "$PROJECT_DIR")" && -n "$SUDO" ]]; then
            $SUDO mkdir -p "$PROJECT_DIR"
            $SUDO chown -R "$(id -u):$(id -g)" "$PROJECT_DIR"
        else
            mkdir -p "$PROJECT_DIR"
        fi
        if [[ -n "$REPO_BRANCH" ]]; then
            info "Клонирую репозиторий ${REPO_URL} (ветка ${REPO_BRANCH}) в ${PROJECT_DIR}..."
            git clone --depth 1 --branch "$REPO_BRANCH" "$REPO_URL" "$PROJECT_DIR"
        else
            info "Клонирую репозиторий ${REPO_URL} (ветка по умолчанию) в ${PROJECT_DIR}..."
            git clone --depth 1 "$REPO_URL" "$PROJECT_DIR"
        fi
    fi
}

configure_firewall_if_ufw() {
    local access_mode="$1"
    local bind_port="$2"
    if ! command -v ufw >/dev/null 2>&1; then
        return 0
    fi
    local ufw_status=""
    ufw_status="$($SUDO ufw status 2>/dev/null | head -n 1 || true)"
    if [[ "$ufw_status" != *"active"* ]]; then
        return 0
    fi

    echo ""
    if [[ "$access_mode" == "1" ]]; then
        read -r -p "Обнаружен активный UFW. Открыть порты 80/tcp и 443/tcp для HTTPS? [Y/n]: " open_fw
        open_fw="${open_fw:-Y}"
        if [[ "$open_fw" =~ ^[Yy]$ ]]; then
            $SUDO ufw allow 80/tcp >/dev/null
            $SUDO ufw allow 443/tcp >/dev/null
            ok "Порты 80 и 443 открыты в UFW"
        fi
    elif [[ "$access_mode" == "3" ]]; then
        read -r -p "Обнаружен активный UFW. Открыть порт ${bind_port}/tcp? [Y/n]: " open_fw
        open_fw="${open_fw:-Y}"
        if [[ "$open_fw" =~ ^[Yy]$ ]]; then
            $SUDO ufw allow "${bind_port}/tcp" >/dev/null
            ok "Порт ${bind_port}/tcp открыт в UFW"
        fi
    fi
}

wait_for_health() {
    local bind_port="$1"
    local url="http://127.0.0.1:${bind_port}/api/v1/health"
    if ! command -v curl >/dev/null 2>&1; then
        warn "curl не найден — пропускаю автоматическую проверку /api/v1/health"
        return 0
    fi

    info "Ожидаю готовность сервера (${url})..."
    for _ in $(seq 1 45); do
        if curl -fsS --max-time 2 "$url" >/dev/null 2>&1; then
            ok "Сервер запущен и отвечает на /api/v1/health!"
            return 0
        fi
        sleep 2
    done

    err "Сервер не ответил за 90 секунд. Посмотрите логи: bash ${PROJECT_DIR}/deploy/manage-server.sh logs"
    return 1
}

main() {
    printf "\n${C_BOLD}=== Установка и настройка VoiceNote Sync Server ===${C_RESET}\n\n"

    install_docker_if_needed
    resolve_project_dir

    local deploy_dir="${PROJECT_DIR}/deploy"
    local env_file="${deploy_dir}/.env"

    if [[ ! -f "${deploy_dir}/docker-compose.yml" ]]; then
        err "Не найден файл ${deploy_dir}/docker-compose.yml"
        exit 1
    fi

    local cur_jwt cur_https cur_bind_host cur_domain cur_port cur_allow_reg cur_invite cur_ttl cur_buf cur_single cur_image
    cur_jwt="$(read_env_value "$env_file" "JWT_SECRET")"
    cur_https="$(read_env_value "$env_file" "ENABLE_HTTPS")"
    cur_bind_host="$(read_env_value "$env_file" "BIND_HOST")"
    cur_domain="$(read_env_value "$env_file" "DOMAIN")"
    cur_port="$(read_env_value "$env_file" "BIND_PORT")"
    cur_allow_reg="$(read_env_value "$env_file" "ALLOW_REGISTRATION")"
    cur_invite="$(read_env_value "$env_file" "INVITE_CODE")"
    cur_ttl="$(read_env_value "$env_file" "AUDIO_TTL_HOURS")"
    cur_buf="$(read_env_value "$env_file" "MAX_USER_AUDIO_BUFFER_MB")"
    cur_single="$(read_env_value "$env_file" "MAX_SINGLE_AUDIO_MB")"
    cur_image="$(read_env_value "$env_file" "VOICENOTE_IMAGE")"

    echo ""
    printf "${C_BOLD}1. Режим доступа к серверу${C_RESET}\n"
    echo "   1) HTTPS с доменом (автоматический SSL Let's Encrypt через встроенный Caddy)"
    echo "   2) За существующим Nginx / reverse-proxy (только 127.0.0.1 — не трогает 80/443)"
    echo "   3) HTTP по IP и порту (открытый порт — для локальной сети или быстрого теста)"

    local default_mode="1"
    if [[ "$cur_https" == "false" && "$cur_bind_host" == "127.0.0.1" ]]; then
        default_mode="2"
    elif [[ "$cur_https" == "false" ]]; then
        default_mode="3"
    elif ! is_container_running "voicenote-caddy" && (is_port_busy 80 || is_port_busy 443); then
        warn "На сервере уже заняты порты 80/443 (например, Nginx/Xray) — рекомендую режим 2."
        default_mode="2"
    fi

    local access_mode=""
    prompt_default "Выберите режим (1, 2 или 3)" "$default_mode" access_mode

    local enable_https="false"
    local bind_host="127.0.0.1"
    local bind_port="${cur_port:-8080}"
    local domain="${cur_domain:-}"

    case "$access_mode" in
        1)
            enable_https="true"
            bind_host="127.0.0.1"
            while true; do
                prompt_default "Введите домен для сервера (например, sync.example.com)" "$domain" domain
                domain="${domain#https://}"
                domain="${domain#http://}"
                domain="${domain%%/*}"
                if [[ -n "$domain" && "$domain" == *.* ]]; then
                    break
                fi
                warn "Укажите корректное доменное имя (например, sync.example.com)."
            done
            info "Убедитесь, что A-запись DNS для ${domain} указывает на IP этого сервера."
            if ! is_container_running "voicenote-caddy" && (is_port_busy 80 || is_port_busy 443); then
                warn "Порт 80 или 443 уже занят на хосте. Caddy не сможет их занять — лучше выбрать режим 2."
            fi
            prompt_host_port "Локальный порт на 127.0.0.1 (для healthcheck)" "${cur_port:-8080}" "$cur_port" bind_port
            ;;
        2)
            enable_https="false"
            bind_host="127.0.0.1"
            domain="${domain:-example.com}"
            prompt_host_port "Локальный порт на 127.0.0.1 для Nginx proxy_pass" "${cur_port:-8080}" "$cur_port" bind_port
            ;;
        *)
            access_mode="3"
            enable_https="false"
            bind_host="0.0.0.0"
            domain="${domain:-localhost}"
            prompt_host_port "Порт на хосте (можно указать свой или принять свободный)" "${cur_port:-8080}" "$cur_port" bind_port
            ;;
    esac

    echo ""
    printf "${C_BOLD}2. Политика регистрации пользователей${C_RESET}\n"
    echo "   1) Открытая регистрация (любой пользователь)"
    echo "   2) По инвайт-коду (рекомендуется для личного или закрытого сервера)"
    echo "   3) Регистрация отключена (вход только для уже существующих аккаунтов)"
    local default_reg_mode="2"
    if [[ "$cur_allow_reg" == "false" ]]; then
        default_reg_mode="3"
    elif [[ "$cur_allow_reg" == "true" && -z "$cur_invite" ]]; then
        default_reg_mode="1"
    fi
    local reg_mode=""
    prompt_default "Выберите режим (1, 2 или 3)" "$default_reg_mode" reg_mode

    local allow_registration="true"
    local invite_code=""
    case "$reg_mode" in
        1)
            allow_registration="true"
            invite_code=""
            ;;
        3)
            allow_registration="false"
            invite_code=""
            ;;
        *)
            allow_registration="true"
            local default_invite="$cur_invite"
            if [[ -z "$default_invite" ]]; then
                default_invite="VN-$(generate_hex_secret 4 | tr '[:lower:]' '[:upper:]')"
            fi
            prompt_default "Инвайт-код для регистрации" "$default_invite" invite_code
            ;;
    esac

    echo ""
    printf "${C_BOLD}3. Лимиты транзитного буфера сжатого аудио${C_RESET}\n"
    local audio_ttl_hours="${cur_ttl:-168}"
    local max_user_mb="${cur_buf:-300}"
    local max_single_mb="${cur_single:-60}"

    while true; do
        prompt_default "Срок хранения аудио в часах (168 = 7 дней)" "$audio_ttl_hours" audio_ttl_hours
        validate_positive_int "$audio_ttl_hours" && break
        warn "Введите положительное целое число."
    done
    while true; do
        prompt_default "Макс. размер буфера на пользователя (МБ)" "$max_user_mb" max_user_mb
        validate_positive_int "$max_user_mb" && break
        warn "Введите положительное целое число."
    done
    while true; do
        prompt_default "Макс. размер одного сжатого аудиофайла (МБ)" "$max_single_mb" max_single_mb
        validate_positive_int "$max_single_mb" && break
        warn "Введите положительное целое число."
    done

    local jwt_secret="$cur_jwt"
    if [[ -z "$jwt_secret" || "$jwt_secret" == change-me* || "${#jwt_secret}" -lt 32 ]]; then
        jwt_secret="$(generate_hex_secret 32)"
        ok "Сгенерирован новый криптостойкий JWT_SECRET"
    else
        ok "Сохранён существующий JWT_SECRET (активные сессии не сбросятся)"
    fi

    # 4. Получение лёгкого Docker-образа без тяжёлой компиляции на VPS
    echo ""
    local resolved_image="${cur_image:-$DEFAULT_PREBUILT_IMAGE}"
    local use_prebuilt_image="true"
    local needs_source_build="false"

    if [[ -n "$DIST_TAR_PATH" ]]; then
        resolved_image="voicenote-server:local"
        use_prebuilt_image="false"
        build_runtime_image_from_tar "$DIST_TAR_PATH" "$PROJECT_DIR" "$resolved_image"
    elif [[ "$FORCE_LOCAL_BUILD" == "true" ]]; then
        resolved_image="voicenote-server:local"
        use_prebuilt_image="false"
        needs_source_build="true"
    else
        if [[ "$resolved_image" == "voicenote-server:local" ]]; then
            resolved_image="$DEFAULT_PREBUILT_IMAGE"
        fi
        info "Пробую скачать готовый лёгкий образ ${resolved_image} (без сборки Gradle на VPS)..."
        if "${DOCKER_CMD[@]}" pull "$resolved_image"; then
            ok "Готовый образ ${resolved_image} загружен!"
            use_prebuilt_image="true"
        else
            warn "Не удалось скачать ${resolved_image} (возможно, пакет GHCR ещё приватный или недоступен)."
            resolved_image="voicenote-server:local"
            use_prebuilt_image="false"
            needs_source_build="true"
        fi
    fi

    cat > "$env_file" <<EOF
# Сгенерировано setup-server.sh ($(date -u '+%Y-%m-%d %H:%M:%S UTC'))
VOICENOTE_IMAGE=${resolved_image}
USE_PREBUILT_IMAGE=${use_prebuilt_image}
JWT_SECRET=${jwt_secret}
ENABLE_HTTPS=${enable_https}
BIND_HOST=${bind_host}
BIND_PORT=${bind_port}
DOMAIN=${domain}
ALLOW_REGISTRATION=${allow_registration}
INVITE_CODE=${invite_code}
AUDIO_TTL_HOURS=${audio_ttl_hours}
MAX_USER_AUDIO_BUFFER_MB=${max_user_mb}
MAX_SINGLE_AUDIO_MB=${max_single_mb}
CLEANUP_INTERVAL_MINUTES=30
EOF
    chmod 600 "$env_file"
    # Не меняем права скриптов в git-репозитории (чтобы не ломать git pull из-за fileMode),
    # скрипты всегда запускаются через bash deploy/...
    # Если переходим на готовый образ (GHCR) или сборку из docker-compose, убираем устаревший override
    if [[ -f "${deploy_dir}/docker-compose.override.yml" ]] && grep -q 'voicenote-server:local' "${deploy_dir}/docker-compose.override.yml" 2>/dev/null; then
        rm -f "${deploy_dir}/docker-compose.override.yml"
    fi
    ok "Конфигурация записана в ${env_file} (права 600)"

    configure_firewall_if_ufw "$access_mode" "$bind_port"

    local compose_args=(-f "${deploy_dir}/docker-compose.yml" --env-file "$env_file")
    if [[ "$enable_https" == "true" ]]; then
        compose_args+=(--profile https)
    fi

    if [[ "$needs_source_build" == "true" ]]; then
        ensure_swap_before_local_build
        info "Собираю образ из исходников и запускаю VoiceNote Sync Server..."
        "${DOCKER_CMD[@]}" compose "${compose_args[@]}" up -d --build
    else
        info "Запускаю VoiceNote Sync Server из готового лёгкого образа..."
        "${DOCKER_CMD[@]}" compose "${compose_args[@]}" up -d --no-build
    fi

    wait_for_health "$bind_port"

    local client_url=""
    case "$access_mode" in
        1) client_url="https://${domain}" ;;
        2) client_url="https://<ВАШ-ДОМЕН>/voicenote (после добавления location в Nginx)" ;;
        *) client_url="http://$(detect_public_ip):${bind_port}" ;;
    esac

    echo ""
    printf "${C_GREEN}${C_BOLD}================================================================${C_RESET}\n"
    printf "${C_GREEN}${C_BOLD}  VoiceNote Sync Server готов к работе!${C_RESET}\n"
    printf "${C_GREEN}${C_BOLD}================================================================${C_RESET}\n"
    printf "  Адрес для приложения:  ${C_BOLD}%s${C_RESET}\n" "$client_url"
    printf "  Образ Docker:          %s\n" "$resolved_image"
    if [[ "$allow_registration" == "true" && -n "$invite_code" ]]; then
        printf "  Инвайт-код:            ${C_BOLD}%s${C_RESET}\n" "$invite_code"
    elif [[ "$allow_registration" == "false" ]]; then
        printf "  Регистрация:           отключена\n"
    else
        printf "  Регистрация:           открыта\n"
    fi
    printf "  Аудио-буфер:           %s МБ / пользователь, TTL %s ч.\n" "$max_user_mb" "$audio_ttl_hours"

    if [[ "$access_mode" == "2" ]]; then
        echo ""
        echo "  Добавьте этот блок в ваш HTTPS server { ... } в Nginx и выполните nginx -t && systemctl reload nginx:"
        cat <<NGINXEOF

    location ^~ /voicenote/ {
        proxy_pass http://127.0.0.1:${bind_port}/;
        proxy_http_version 1.1;
        proxy_set_header Host \$host;
        proxy_set_header X-Real-IP \$remote_addr;
        proxy_set_header X-Forwarded-For \$proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto https;
        client_max_body_size 70m;
        proxy_request_buffering off;
        proxy_buffering off;
        proxy_read_timeout 300s;
        proxy_send_timeout 300s;
    }
NGINXEOF
    fi

    echo ""
    echo "  Полезные команды управления:"
    echo "    bash ${deploy_dir}/manage-server.sh status       # статус и healthcheck"
    echo "    bash ${deploy_dir}/manage-server.sh logs         # просмотр логов"
    echo "    bash ${deploy_dir}/manage-server.sh update       # обновить образ (быстрый pull)"
    echo "    bash ${deploy_dir}/manage-server.sh backup       # резервная копия БД"
    echo "    bash ${deploy_dir}/manage-server.sh reconfigure  # изменить настройки"
    printf "${C_GREEN}${C_BOLD}================================================================${C_RESET}\n\n"
}

main "$@"
