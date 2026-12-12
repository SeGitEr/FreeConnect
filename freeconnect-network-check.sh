#!/bin/sh

# Run in Termux with curl. The report goes to stdout only.
set -u

case "${1-}" in
    wifi|mobile) network=$1 ;;
    *) printf 'Использование: sh %s wifi|mobile direct|byedpi|alt11|alt13\n' "$0" >&2; exit 2 ;;
esac
case "${2-}" in
    direct|byedpi|alt11|alt13) profile=$2 ;;
    *) printf 'Укажи профиль: direct, byedpi, alt11 или alt13.\n' >&2; exit 2 ;;
esac
if ! command -v curl >/dev/null 2>&1; then
    printf 'Для проверки нужен curl. В Termux: pkg install curl\n' >&2
    exit 2
fi

printf 'FreeConnect · проверка сети\nРежим: %s · %s\n' "$network" "$profile"
printf 'Время до каждого этапа указано от начала запроса.\n'

probe() {
    name=$1
    url=$2
    shift 2
    code=0
    metrics=$(curl -q --silent --http1.1 --connect-timeout 4 --max-time 8 \
        --output /dev/null --write-out '%{http_code} %{time_namelookup} %{time_connect} %{time_appconnect} %{time_starttransfer} %{time_total} %{size_download}' \
        "$@" "$url") || code=$?
    # curl emits numeric fields with spaces and no user or network identifiers.
    set -- $metrics
    if [ "$#" -ne 7 ]; then
        printf '%s · ошибка curl %s\n' "$name" "$code"
        return
    fi
    case "$code" in
        0) stage="HTTP $1" ;;
        6) stage=DNS ;;
        7) stage=TCP ;;
        35|51|60|77) stage=TLS ;;
        28|52|55|56)
            if [ "$5" != 0.000000 ]; then stage="Данные"
            elif [ "$4" != 0.000000 ]; then stage="HTTP"
            elif [ "$3" != 0.000000 ]; then stage="TLS"
            elif [ "$2" != 0.000000 ]; then stage="TCP"
            else stage="DNS"
            fi
            if [ "$code" -eq 28 ]; then stage="$stage · тайм-аут"
            else stage="$stage · ошибка curl $code"
            fi ;;
        63) stage="HTTP $1 · превышен размер диапазона" ;;
        *) stage="ошибка curl $code" ;;
    esac
    printf '%s · %s · DNS=%s TCP=%s TLS=%s первый_байт=%s итог=%s с · %s байт\n' \
        "$name" "$stage" "$2" "$3" "$4" "$5" "$6" "$7"
}

probe YouTube 'https://www.youtube.com/generate_204'
probe redirector.googlevideo.com 'https://redirector.googlevideo.com/'
probe manifest.googlevideo.com 'https://manifest.googlevideo.com/'
probe 'Тестовый MP4' 'https://storage.googleapis.com/exoplayer-test-media-0/BigBuckBunny_320x180.mp4' \
    --range 0-65535 --max-filesize 65536
