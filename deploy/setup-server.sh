#!/usr/bin/env bash
set -euo pipefail

# ==============================================================================
# VoiceNote Sync Server — интерактивный установщик и конфигуратор для Linux VPS
#
# Можно запускать двумя способами:
#   1. Скопировать один этот файл на чистый VPS и выполнить: bash setup-server.sh
#   2. Запустить прямо из клонированного репозитория: bash deploy/setup-server.sh
# ==============================================================================

REPO_URL="${VOICENOTE_REPO_URL:-https://github.com/3qtry/voicenote-project.git}"
REPO_BRANCH="${VOICENOTE_BRANCH:-}"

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
    # При повторном запуске (reconfigure) собственный работающий контейнер не считаем конфликтом
    if [[ -n "$existing_own_port" && "$port" == "$existing_own_port" ]] && is_container_running "voicenote-server"; then
        return 0
    fi
    return 1
}

find_random_free_port() {
    local candidate=""
    local attempt=0
    while [[ "$attempt" -lt 40 ]]; do
        # Диапазон 18000..47999 — вне системных и типовых портов сервисов
        candidate=$(( 18000 + (RANDOM % 30000) ))
        if ! is_port_busy "$candidate"; then
            printf '%s' "$candidate"
            return 0
        fi
        attempt=$((attempt + 1))
    done
    # Запасной линейный поиск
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

resolve_project_dir() {
    local script_dir=""
    script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

    # Случай 1: скрипт запущен прямо из папки deploy/ внутри репозитория
    if [[ -f "$script_dir/docker-compose.yml" && -f "$script_dir/../server/Dockerfile" ]]; then
        PROJECT_DIR="$(cd "$script_dir/.." && pwd)"
        ok "Обнаружен локальный репозиторий: $PROJECT_DIR"
        return 0
    fi

    # Случай 2: скрипт запущен отдельно на чистом VPS — клонируем репозиторий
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
            git -C "$PROJECT_DIR" pull --ff-only origin "$REPO_BRANCH"
        else
            info "Директория уже содержит git-репозиторий — обновляю текущую ветку..."
            git -C "$PROJECT_DIR" pull --ff-only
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
    local enable_https="$1"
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
    if [[ "$enable_https" == "true" ]]; then
        read -r -p "Обнаружен активный UFW. Открыть порты 80/tcp и 443/tcp для HTTPS? [Y/n]: " open_fw
        open_fw="${open_fw:-Y}"
        if [[ "$open_fw" =~ ^[Yy]$ ]]; then
            $SUDO ufw allow 80/tcp >/dev/null
            $SUDO ufw allow 443/tcp >/dev/null
            ok "Порты 80 и 443 открыты в UFW"
        fi
    else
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

    # Подгружаем текущие значения при повторном запуске, чтобы не сбрасывать секрет и настройки
    local cur_jwt cur_https cur_domain cur_port cur_allow_reg cur_invite cur_ttl cur_buf cur_single
    cur_jwt="$(read_env_value "$env_file" "JWT_SECRET")"
    cur_https="$(read_env_value "$env_file" "ENABLE_HTTPS")"
    cur_domain="$(read_env_value "$env_file" "DOMAIN")"
    cur_port="$(read_env_value "$env_file" "BIND_PORT")"
    cur_allow_reg="$(read_env_value "$env_file" "ALLOW_REGISTRATION")"
    cur_invite="$(read_env_value "$env_file" "INVITE_CODE")"
    cur_ttl="$(read_env_value "$env_file" "AUDIO_TTL_HOURS")"
    cur_buf="$(read_env_value "$env_file" "MAX_USER_AUDIO_BUFFER_MB")"
    cur_single="$(read_env_value "$env_file" "MAX_SINGLE_AUDIO_MB")"

    echo ""
    printf "${C_BOLD}1. Режим доступа к серверу${C_RESET}\n"
    echo "   1) HTTPS с доменом (автоматический SSL Let's Encrypt через Caddy — рекомендуется для VPS)"
    echo "   2) HTTP по IP и порту (для локальной сети, тестов или за своим Nginx/Traefik)"
    local default_mode="1"
    if [[ "$cur_https" == "false" ]]; then
        default_mode="2"
    fi
    local access_mode=""
    prompt_default "Выберите режим (1 или 2)" "$default_mode" access_mode

    local enable_https="false"
    local bind_host="0.0.0.0"
    local bind_port="${cur_port:-8080}"
    local domain="${cur_domain:-}"

    if [[ "$access_mode" == "1" ]]; then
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
            warn "Укажите корректное доменное имя (должно содержать точку, например sync.example.com)."
        done
        info "Убедитесь, что A-запись DNS для ${domain} указывает на IP этого сервера."

        if ! is_container_running "voicenote-caddy"; then
            if is_port_busy 80 || is_port_busy 443; then
                warn "Порт 80 или 443 уже занят на хосте (например, Nginx/Apache). Caddy не сможет их занять."
                warn "Если у вас уже есть веб-сервер, выберите режим 2 (HTTP) и проксируйте запросы на него."
            fi
        fi

        prompt_host_port "Локальный порт на 127.0.0.1 (для healthcheck и manage-server.sh)" "${cur_port:-8080}" "$cur_port" bind_port
    else
        enable_https="false"
        bind_host="0.0.0.0"
        domain="${domain:-localhost}"
        prompt_host_port "Порт на хосте (можно указать свой или принять свободный)" "${cur_port:-8080}" "$cur_port" bind_port
    fi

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

    cat > "$env_file" <<EOF
# Сгенерировано setup-server.sh ($(date -u '+%Y-%m-%d %H:%M:%S UTC'))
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
    chmod +x "${deploy_dir}/setup-server.sh" "${deploy_dir}/manage-server.sh" 2>/dev/null || true
    ok "Конфигурация записана в ${env_file} (права 600)"

    configure_firewall_if_ufw "$enable_https" "$bind_port"

    echo ""
    info "Собираю Docker-образ и запускаю VoiceNote Sync Server (первая сборка занимает 1–3 минуты)..."
    local compose_args=(-f "${deploy_dir}/docker-compose.yml" --env-file "$env_file")
    if [[ "$enable_https" == "true" ]]; then
        "${DOCKER_CMD[@]}" compose "${compose_args[@]}" --profile https up -d --build
    else
        "${DOCKER_CMD[@]}" compose "${compose_args[@]}" up -d --build
    fi

    wait_for_health "$bind_port"

    local client_url=""
    if [[ "$enable_https" == "true" ]]; then
        client_url="https://${domain}"
    else
        client_url="http://$(detect_public_ip):${bind_port}"
    fi

    echo ""
    printf "${C_GREEN}${C_BOLD}================================================================${C_RESET}\n"
    printf "${C_GREEN}${C_BOLD}  VoiceNote Sync Server готов к подключению!${C_RESET}\n"
    printf "${C_GREEN}${C_BOLD}================================================================${C_RESET}\n"
    printf "  Адрес для приложения:  ${C_BOLD}%s${C_RESET}\n" "$client_url"
    if [[ "$allow_registration" == "true" && -n "$invite_code" ]]; then
        printf "  Инвайт-код:            ${C_BOLD}%s${C_RESET}\n" "$invite_code"
    elif [[ "$allow_registration" == "false" ]]; then
        printf "  Регистрация:           отключена\n"
    else
        printf "  Регистрация:           открыта\n"
    fi
    printf "  Аудио-буфер:           %s МБ / пользователь, TTL %s ч.\n" "$max_user_mb" "$audio_ttl_hours"
    echo ""
    echo "  В приложении VoiceNote откройте:"
    echo "    «Модели и аккаунт» → «Аккаунт и синк» → вставьте адрес выше → «Проверить сервер»"
    echo ""
    echo "  Полезные команды управления:"
    echo "    bash ${deploy_dir}/manage-server.sh status       # статус и healthcheck"
    echo "    bash ${deploy_dir}/manage-server.sh logs         # просмотр логов"
    echo "    bash ${deploy_dir}/manage-server.sh update       # обновить код и пересобрать"
    echo "    bash ${deploy_dir}/manage-server.sh backup       # резервная копия БД"
    echo "    bash ${deploy_dir}/manage-server.sh reconfigure  # изменить настройки"
    printf "${C_GREEN}${C_BOLD}================================================================${C_RESET}\n\n"
}

main "$@"
