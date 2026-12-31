# keeps $1 connections open; one that is cut is opened again, as any messenger does
i=0; while [ $i -lt $1 ]; do i=$((i + 1)); ( sleep $((i * 4)); while :; do (echo hello; sleep 99999) | nc 93.184.215.14 443 >/dev/null 2>&1; sleep 2; done ) & done; wait
