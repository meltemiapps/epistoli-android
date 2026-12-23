#!/usr/bin/env bash
# brand_check.sh: brand strings the app uses live only in gradle.properties and res/values/brand.xml.
set -euo pipefail
cd "$(dirname "$0")/.."
GREEK='Επιστολή'; OLD='[Ee][Tt][Ee][Ss][Ii][Aa]|Ετησία|ΕΤΗΣΙΑ'; fail=0
bad() { echo "brand_check: $1"; fail=1; }
while IFS= read -r f; do
  [[ -f "$f" ]] || continue
  case "$f" in
    app/src/main/res/values/brand.xml|scripts/brand_check.sh) ;;
    app/src/main/*|app/src/release/*|app/src/hooks/*|*.kts|gradle.properties)
      grep -HnF "$GREEK" "$f" && bad "'$GREEK' is hard-coded in $f" ;;
  esac
  case "$f" in
    app/src/main/*.kt|app/src/release/*.kt|app/src/hooks/*.kt)
      # Package names in lower case are fine.
      grep -HnE '"[^"]*Epistoli[^"]*"' "$f" && bad "the brand is inside a string in $f (use Brand)" ;;
  esac
  [[ "$f" == scripts/brand_check.sh ]] || { grep -IHnE "$OLD" "$f" && bad "old working name in $f"; }
done < <(git ls-files --cached --others --exclude-standard)
grep -qF ">$GREEK<" app/src/main/res/values/brand.xml || bad "brand.xml doesn't hold '$GREEK'"
[[ $fail -eq 0 ]] && echo "brand_check: OK"
exit $fail
