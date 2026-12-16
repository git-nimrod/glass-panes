#!/bin/sh

case "$1" in
    bound|renew)
        busybox ifconfig "$interface" "$ip" \
            netmask "$subnet" up

        if [ -n "${router:-}" ]; then
            busybox route del default 2>/dev/null || true
            busybox route add default gw ${router%% *} \
                dev "$interface"
        fi

        if [ -n "${dns:-}" ]; then
            : > /etc/resolv.conf
            for server in $dns; do
                echo "nameserver $server" >> /etc/resolv.conf
            done
        fi
        ;;
esac
