#!/bin/sh
# Elenca risorse e file Kotlin probabilmente non referenziati.
# Uso: sh scripts/find-unused.sh
cd "$(dirname "$0")/.." || exit 1
SRC=app/src/main

echo "== RISORSE NON REFERENZIATE =="
find "$SRC/res" -type f \( -name '*.xml' -o -name '*.png' -o -name '*.webp' -o -name '*.jpg' \) | while read -r f; do
  case "$f" in */values*/*) continue ;; esac   # i valori si referenziano per nome interno: li controlla lint
  name=$(basename "$f" | sed 's/\.[^.]*$//')
  hits=$(grep -rIl --exclude-dir=build \
    -e "@[a-z]*/$name\"" -e "@[a-z]*/$name<" -e "R\.[a-z]*\.$name" \
    "$SRC" 2>/dev/null | grep -v "^$f$" | wc -l | tr -d ' ')
  if [ "$hits" = "0" ]; then echo "  $f"; fi
done

echo "== FILE KOTLIN NON REFERENZIATI =="
find "$SRC/java" -name '*.kt' | while read -r f; do
  base=$(basename "$f" .kt)
  hits=$(grep -rIl --include='*.kt' --include='*.xml' \
    -e "$base" "$SRC" 2>/dev/null | grep -v "^$f$" | wc -l | tr -d ' ')
  if [ "$hits" = "0" ]; then echo "  $f"; fi
done

echo "== NOTE =="
echo " - Rileva riferimenti R.xxx e @tipo/nome: non la reflection (getIdentifier)."
echo " - Eseguilo DOPO aver completato tutti i passi, altrimenti i file nuovi risulteranno orfani."
echo " - Verifica sempre a mano prima di eliminare."
