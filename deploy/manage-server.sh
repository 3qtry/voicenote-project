#!/usr/bin/env bash
set -euo pipefail

# ==============================================================================
# VoiceNote Sync Server — управление запущенным сервером на VPS
# Использование: bash deploy/manage-server.sh <status|logs|start|stop|restart|update|backup|reconfigure>
# ==============================================================================

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
ENV_FILE="${SCRIPT_DIR}/.env"
COMPOSE_FILE="${SCRIPT_DIR}/docker-compose.yml"

SUDO=""
if [[ "${EUID:-$(id -u)}" -ne 0 ]] && command -v sudo >/dev/null 2>&1; then
    SUDO="sudo"
fi

DOCKER_CMD=(docker)
if ! docker info >/dev/null 2>&1; then
    if [[ -n "$SUDO" ]] && $SUDO docker info >/dev/null 2>&1; then
        DOCKER_CMD=($SUDO docker)
    else
        echo "Ошибка: Docker недоступен. Запустите службу docker или проверьте права." >&2
        exit 1
    fi
fi

read_env() {
    local key="$1"
    local fallback="${2:-}"
    if [[ -f "$ENV_FILE" ]]; then
        local val=""
        val="$(grep -E "^${key}=" "$ENV_FILE" | tail -n 1 | cut -d'=' -f2- | tr -d '\r' || true)"
        if [[ -n "$val" ]]; then
            printf '%s' "$val"
            return 0
        fi
    fi
    printf '%s' "$fallback"
}

require_env() {
    if [[ ! -f "$ENV_FILE" ]]; then
        echo "Файл ${ENV_FILE} не найден. Сначала выполните: bash ${SCRIPT_DIR}/setup-server.sh" >&2
        exit 1
    fi
}

run_compose() {
    local enable_https
    enable_https="$(read_env "ENABLE_HTTPS" "false")"
    local args=(-f "$COMPOSE_FILE" --env-file "$ENV_FILE")
    if [[ "$enable_https" == "true" ]]; then
        args+=(--profile https)
    fi
    "${DOCKER_CMD[@]}" compose "${args[@]}" "$@"
}

cmd_status() {
    require_env
    local bind_port
    bind_port="$(read_env "BIND_PORT" "8080")"
    echo "=== Контейнеры ==="
    run_compose ps
    echo ""
    echo "=== Проверка API (http://127.0.0.1:${bind_port}/api/v1/info) ==="
    if command -v curl >/dev/null 2>&1; then
        if curl -fsS --max-time 3 "http://127.0.0.1:${bind_port}/api/v1/info"; then
            echo ""
        else
            echo "API не отвечает на локальном порту ${bind_port}"
        fi
    else
        echo "curl не установлен"
    fi
    echo ""
    echo "=== Занятое место в /data ==="
    "${DOCKER_CMD[@]}" exec voicenote-server du -sh /data /data/audio 2>/dev/null || echo "Контейнер не запущен"
}

cmd_logs() {
    require_env
    run_compose logs -f --tail=100
}

cmd_start() {
    require_env
    run_compose up -d
}

cmd_stop() {
    require_env
    run_compose down
}

cmd_restart() {
    require_env
    run_compose restart
}

cmd_update() {
    require_env
    if [[ -d "${PROJECT_DIR}/.git" ]]; then
        echo "Обновляю исходный код из Git..."
        git -C "$PROJECT_DIR" pull --ff-only
    fi
    echo "Пересобираю и перезапускаю сервер (данные в томе сохраняются)..."
    run_compose up -d --build
    cmd_status
}

cmd_backup() {
    require_env
    local backup_dir="${SCRIPT_DIR}/backups"
    mkdir -p "$backup_dir"
    local out_file="${1:-${backup_dir}/voicenote-db-$(date -u '+%Y%m%d-%H%M%S').tar.gz}"

    echo "Создаю резервную копию БД SQLite (voicenote.db + WAL) в ${out_file}..."
    "${DOCKER_CMD[@]}" exec voicenote-server tar -czf - -C /data voicenote.db voicenote.db-wal voicenote.db-shm 2>/dev/null > "$out_file" \
        || "${DOCKER_CMD[@]}" exec voicenote-server tar -czf - -C /data voicenote.db > "$out_file"
    chmod 600 "$out_file"
    echo "Готово: ${out_file} ($(du -h "$out_file" | awk '{print $1}'))"
}

cmd_reconfigure() {
    exec bash "${SCRIPT_DIR}/setup-server.sh"
}

usage() {
    cat <<EOF
Управление VoiceNote Sync Server:
  bash deploy/manage-server.sh status        Статус контейнеров, /api/v1/info и размер /data
  bash deploy/manage-server.sh logs          Просмотр логов в реальном времени
  bash deploy/manage-server.sh start         Запустить сервер
  bash deploy/manage-server.sh stop          Остановить сервер
  bash deploy/manage-server.sh restart       Перезапустить сервер
  bash deploy/manage-server.sh update        Обновить репозиторий (git pull) и пересобрать контейнер
  bash deploy/manage-server.sh backup [path] Сделать резервную копию базы SQLite
  bash deploy/manage-server.sh reconfigure   Запустить мастер настройки (сохраняет JWT_SECRET)
EOF
}

case "${1:-}" in
    status)      cmd_status ;;
    logs)        cmd_logs ;;
    start)       cmd_start ;;
    stop)        cmd_stop ;;
    restart)     cmd_restart ;;
    update)      cmd_update ;;
    backup)      cmd_backup "${2:-}" ;;
    reconfigure) cmd_reconfigure ;;
    *)           usage; exit 1 ;;
esac
