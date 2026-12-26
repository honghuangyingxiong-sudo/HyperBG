#!/data/data/com.termux/files/usr/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
# Termux aapt2 optimize may generate metadata without the actual output.
# Use R8-shrunk binary resources directly and let AGP align and sign.
bash native/build.sh
flags=(--offline --max-workers=2 -x :app:mergeLiteComposeMapping -x :app:produceLiteComposeMapping -x :app:lintVitalLite)
studio build . :app:convertShrunkResourcesToBinaryLite "${flags[@]}" </dev/null
dir=app/build/intermediates/optimized_processed_res/lite/optimizeLiteResources
mkdir -p "$dir"
cp app/build/intermediates/shrunk_resources_binary_format/lite/convertShrunkResourcesToBinaryLite/shrunk-resources-binary-format-lite.ap_ "$dir/resources-lite-optimize.ap_"
python - "$dir" <<'PY'
import json,sys,pathlib
p=pathlib.Path(sys.argv[1])
src=p.parents[2]/'shrunk_resources_binary_format/lite/convertShrunkResourcesToBinaryLite/output-metadata.json'
data=json.loads(src.read_text())
data['artifactType']['type']='OPTIMIZED_PROCESSED_RES'
data['elements'][0]['outputFile']='resources-lite-optimize.ap_'
(p/'output-metadata.json').write_text(json.dumps(data))
PY
studio build . :app:assembleLite -x :app:optimizeLiteResources "${flags[@]}" </dev/null
apk=app/build/outputs/apk/lite/app-lite.apk
apksigner verify --print-certs "$apk"
zipalign -c -P 16 4 "$apk"
