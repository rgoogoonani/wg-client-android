# Prints the address a request from this shell arrives from (see host.py /ip).
printf 'GET /ip HTTP/1.0\r\n\r\n' | timeout 6 nc -w 4 "$1" 8099 2>/dev/null | tail -n 1
