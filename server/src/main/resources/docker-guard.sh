# Runner puts this in front of "docker" for the commands of a run. It passes everything on, except Compose calls that
# would reach containers or data outside the run. The lines above set: real, standalone, project, folder.

refuse() {
  echo "$1" > "$folder/refused"
  echo "Runner: $1" >&2
  exit 97
}

# The position of the first word after the options. Options in $1 take a value.
with_value=$1; shift
start=1
if [ "$standalone" = no ]; then
  skip=no; position=0; found=no
  for word in "$@"; do
    position=$((position + 1))
    if [ "$skip" = yes ]; then skip=no; continue; fi
    case $word in
      -c|--context|-H|--host|-l|--log-level|--config) skip=yes ;;
      -*) ;;
      compose) found=yes; break ;;
      *) break ;;
    esac
  done
  [ "$found" = yes ] || exec "$real" "$@"
  start=$((position + 1))
fi

: > "$folder/used"
name=${COMPOSE_PROJECT_NAME-}
command=; position=0; previous=
for word in "$@"; do
  position=$((position + 1))
  [ "$position" -ge "$start" ] || continue
  if [ -n "$previous" ]; then
    case $previous in -p|--project-name) name=$word ;; esac
    previous=; continue
  fi
  case $word in
    --project-name=*) name=${word#*=} ;;
    -p?*) name=${word#-p}; name=${name#=} ;;
    -*=*) ;;
    -*) case " $with_value " in *" $word "*) previous=$word ;; esac ;;
    *) command=$word; break ;;
  esac
done
[ "$name" = "$project" ] || refuse "A command sets the Compose project name \"$name\". Remove it, so that Runner can keep its containers apart from yours."

case $command in
  up|create|run|start|down)
    # Compose itself says which volumes it would use, with the same files, folder and variables.
    shared=$(
      total=$#; last=$((position - 1)); position=0
      for word in "$@"; do position=$((position + 1)); [ "$position" -gt "$last" ] || set -- "$@" "$word"; done
      shift "$total"
      "$real" "$@" config --format json 2>/dev/null | awk -v own="${project}_" '
        /^  "volumes": [{]/ { inside = 1; next }
        /^  [}]/ { inside = 0 }
        inside && /^    "/ { name = ""; external = 0 }
        inside && /^      "name": / { name = $0; sub(/^ *"name": "/, "", name); sub(/",?$/, "", name) }
        inside && /^      "external": true/ { external = 1 }
        inside && /^    [}]/ && name != "" && !external && index(name, own) != 1 { print name }' | paste -s -d ' ' -
    )
    [ -z "$shared" ] || refuse "The Compose file gives a fixed name to volume $shared, so a run would use and delete your own data. Remove \"name\" from it."
    ;;
esac
exec "$real" "$@"
