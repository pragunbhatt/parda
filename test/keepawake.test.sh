#!/bin/zsh
# Runs the real "Keep Mac awake" helper against a fake pmset. The Mac's own sleep settings are never changed.
cd "$(dirname "$0")/.."
APP=build/mac.noindex/Parda.app/Contents/MacOS/Parda
T=$(mktemp -d)
FLAG="$T/it's on"   # an awkward name on purpose: the helper has to quote it correctly
failed=0

cat > "$T/pmset" <<P
#!/bin/sh
case "\$*" in
  "-g batt") cat "$T/battery" ;;
  *) echo "\$*" >> "$T/log-\$PARDA_CASE" ;;
esac
P
chmod +x "$T/pmset"

battery() { # source, state
  printf "Now drawing from '%s'\n -InternalBattery-0 (id=1)\t%s\n" "$1" "$2" > "$T/battery"
}

start() { # case, process to watch
  "$APP" --print-helper "$FLAG$1" "$2" | sed "s#/usr/bin/pmset#$T/pmset#g" > "$T/helper-$1.sh"
  touch "$FLAG$1"
  PARDA_CASE=$1 sh "$T/helper-$1.sh"
}

expect() { # case, what pmset was told, what it means
  local got=$(tr '\n' ',' < "$T/log-$1")
  if [ "$got" = "$2" ]; then
    echo "ok   $3"
  else
    echo "FAIL $3 (got $got)"
    failed=1
  fi
}

ON="-a disablesleep 1,"
ON_THEN_OFF="-a disablesleep 1,-a disablesleep 0,"

sleep 60 &
app=$!
battery "Battery Power" "100%; discharging; 5:36 remaining"
start off $app
start crash $app
sleep 3
expect off "$ON" "stays awake at 100% battery"

rm "$FLAG"off
sleep 3
expect off "$ON_THEN_OFF" "turning it off restores sleep"
expect crash "$ON" "other session still awake"

kill $app
sleep 3
expect crash "$ON_THEN_OFF" "app crash restores sleep"

battery "Battery Power" "9%; discharging; 0:20 remaining"
start low $$
sleep 1
expect low "$ON_THEN_OFF" "low battery restores sleep"

battery "AC Power" "9%; charging"
start ac $$
sleep 3
expect ac "$ON" "low but charging stays awake"

rm "$FLAG"ac
sleep 3
expect ac "$ON_THEN_OFF" "and restores afterwards"

rm -rf "$T"
exit $failed
