#!/bin/sh

JAR_NAME="hbase-client-2.4.17.jar"
TARGET_DIR="./lib"
MAVEN_COORD="org.apache.hbase:hbase-client:2.4.17"
DIRECT_URL="https://repo1.maven.org/maven2/org/apache/hbase/hbase-client/2.4.17/hbase-client-2.4.17.jar"

mkdir -p "$TARGET_DIR"

echo ">>> HBase Client vendoring başlıyor..."

# 1) MAVEN VARSA MAVEN İLE İNDİR
if command -v mvn >/dev/null 2>&1; then
    echo ">>> Maven bulundu, mvn dependency:copy kullanılıyor..."
    mvn dependency:copy \
        -Dartifact="$MAVEN_COORD" \
        -DoutputDirectory="$TARGET_DIR" && {
        echo ">>> Başarılı: $TARGET_DIR/$JAR_NAME"
        exit 0
    }
    echo "!!! Maven indirme başarısız oldu, wget/curl deneniyor..."
fi

# 2) WGET VARSA
if command -v wget >/dev/null 2>&1; then
    echo ">>> wget bulundu, jar indiriliyor..."
    wget -O "$TARGET_DIR/$JAR_NAME" "$DIRECT_URL" && {
        echo ">>> Başarılı: $TARGET_DIR/$JAR_NAME"
        exit 0
    }
    echo "!!! wget indirme başarısız oldu, curl deneniyor..."
fi

# 3) CURL VARSA
if command -v curl >/dev/null 2>&1; then
    echo ">>> curl bulundu, jar indiriliyor..."
    curl -L -o "$TARGET_DIR/$JAR_NAME" "$DIRECT_URL" && {
        echo ">>> Başarılı: $TARGET_DIR/$JAR_NAME"
        exit 0
    }
    echo "!!! curl indirme başarısız oldu."
fi

echo "!!! mvn, wget veya curl bulunamadı ya da hepsi başarısız oldu."
exit 1