#!/bin/bash
# تنزيل APK إصدار من GitHub مع إعادة محاولة محدودة.
#
# الاستعمال:
#   download-release-apk.sh <tag> <pattern> <output> <attempts> <delay-seconds>
#
# سير الدلتا يشتغل عند نشر الإصدار، وقد لا يكون APK الجديد رُفع بعد
# (النشر ثم رفع الأصول خطوتان)، فالتنزيل الفوري الواحد يفشل ولا يُعاد
# تشغيل السير عند رفع الملف. لذلك ننتظر ظهوره بإعادة محاولة محدودة.
# وغياب APK (الجديد بعد الانتظار، أو السابق) فشل صريح بـ exit 1 دائمًا:
# لا نجاح صامت بلا دلتا (عيب كونان 2490 في v0.3.72: السير 51357377219
# فشل بـ no assets to download قبل اكتمال رفع APK الجديد).
set -u

TAG=$1
PATTERN=$2
OUTPUT=$3
ATTEMPTS=$4
DELAY=$5

attempt=1
while [ "$attempt" -le "$ATTEMPTS" ]; do
  if gh release download "$TAG" --pattern "$PATTERN" --output "$OUTPUT" --clobber \
      && [ -s "$OUTPUT" ]; then
    echo "نُزّل APK الإصدار $TAG في المحاولة $attempt/$ATTEMPTS"
    exit 0
  fi
  echo "APK الإصدار $TAG غير متاح بعد (محاولة $attempt/$ATTEMPTS)"
  if [ "$attempt" -lt "$ATTEMPTS" ]; then
    sleep "$DELAY"
  fi
  attempt=$((attempt + 1))
done

echo "خطأ: لا APK للإصدار $TAG بنمط $PATTERN بعد $ATTEMPTS محاولة — فشل صريح، لا دلتا" >&2
exit 1
