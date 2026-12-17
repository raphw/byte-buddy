# Builds the Byte Buddy fuzzing harnesses for ClusterFuzzLite and OSS-Fuzz.
#
# The base image provides a JDK and the Jazzer driver and agent (seeded into $OUT). The Maven installed below is used in
# build.sh rather than the project's Maven wrapper so that the wrapper's checksum-enforcement extension is not involved
# in the container build.
FROM gcr.io/oss-fuzz-base/base-builder-jvm@sha256:b1d95ac60392fd9958b4da1d45e1b4337a743c7012853f95a529177ef0ec50c4

# The base image has no Maven, so install one and expose it as $MVN for build.sh.
RUN curl -L https://archive.apache.org/dist/maven/maven-3/3.9.9/binaries/apache-maven-3.9.9-bin.zip -o maven.zip \
    && unzip -q maven.zip -d $SRC/maven \
    && rm maven.zip
ENV MVN="$SRC/maven/apache-maven-3.9.9/bin/mvn --batch-mode --no-transfer-progress"

COPY . $SRC/byte-buddy
WORKDIR $SRC/byte-buddy
COPY .clusterfuzzlite/build.sh $SRC/
