FROM alpine:3.23 AS dependencies
RUN apk add --no-cache curl
WORKDIR /lib/app
COPY pom.xml runtime.lock /tmp/
RUN cd /tmp && sed -i 's/\r$//' pom.xml runtime.lock && \
    head -1 runtime.lock | sha256sum -c - || (echo 'Regenerate runtime.lock with tests/acceptance/runtime_lock.py'; exit 1)
RUN tail -n +2 /tmp/runtime.lock > /tmp/libs && \
    awk '{print "url = https://repo.maven.apache.org/maven2/" $2; print "remote-name"}' /tmp/libs > /tmp/urls && \
    curl -fsS --parallel --parallel-max 12 --retry 2 -K /tmp/urls && \
    awk '{n=split($2,a,"/"); print $1 "  " a[n]}' /tmp/libs | sha256sum -c -

FROM dependencies AS compiler
RUN curl -fsS --retry 2 -o /tmp/ecj.jar https://repo.maven.apache.org/maven2/org/eclipse/jdt/ecj/3.40.0/ecj-3.40.0.jar && \
    echo "05cc22a24e7982970f63a405fc6c820bc80b806f27f3c5a6236fc475f8f7152b  /tmp/ecj.jar" | sha256sum -c -

# Compile on the same Java 21 base as the runtime without pulling an additional JDK.
FROM eclipse-temurin:21-jre-alpine AS build
WORKDIR /build
COPY --from=compiler /tmp/ecj.jar /tmp/ecj.jar
COPY --from=dependencies /lib/app lib
COPY src/main src/main
RUN find src/main/java -name '*.java' > sources && \
    java -XX:TieredStopAtLevel=1 -jar /tmp/ecj.jar -21 -encoding UTF-8 -parameters -g -proc:none \
        -cp "$(echo lib/*.jar | tr ' ' ':')" -d classes @sources && \
    cp -R src/main/resources/. classes/

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
COPY --from=dependencies /lib/app lib
COPY --from=build /build/classes classes
USER 10001
ENTRYPOINT ["java","-XX:TieredStopAtLevel=1","-cp","classes:lib/*","ru.taskflow.TaskFlowApplication"]
