# =============================================================================
# The backend as a container image.
#
# Build from the repository root:
#   docker build -t helpdesk-backend ./backend
# or, together with the database and the mail server:
#   docker compose --profile full up --build
#
# Base images are pinned to an exact version AND its digest, so the same
# Dockerfile always produces the same runtime, today and in six months.
# Update both lines together when a new Java 21 patch comes out.
# =============================================================================

# -----------------------------------------------------------------------------
# Stage 1: build the jar with the Maven wrapper.
# Needs the full JDK (a compiler); the finished image does not.
# -----------------------------------------------------------------------------
FROM eclipse-temurin:21.0.13.1_2-jdk-alpine-3.24@sha256:c07bb82e004a166b5d3d63b84ad70e2e822f228505e2e0c0b8dfdc2890d22f13 AS build

WORKDIR /build

# The dependency list first, without any source code. Docker caches the result of
# every step, so as long as pom.xml does not change, the ~100 dependencies are
# taken from the cache instead of being downloaded again. Changing one Java class
# therefore never re-downloads them.
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./

# This first wrapper call is also the one that downloads Maven itself, and Maven Central
# rate-limits CI runners: on 16 December it answered 404 once and 429 once, in two of the
# three image builds that day, each time failing the whole build. The deploy builds this same Dockerfile, so a refused
# download there fails a release, not just a pull request. Hence a few attempts with a
# growing wait. It still fails if Central really cannot be reached - retrying is not the
# same as ignoring, and a build that cannot fetch its dependencies must not continue.
RUN set -e; \
    for attempt in 1 2 3 4 5; do \
      if ./mvnw -B -ntp dependency:go-offline; then break; fi; \
      if [ "$attempt" = 5 ]; then \
        echo "Maven Central could not be reached after 5 attempts; giving up."; \
        exit 1; \
      fi; \
      echo "Maven download failed (attempt $attempt of 5); waiting $((attempt * 15))s."; \
      sleep $((attempt * 15)); \
    done

# Now the source. A change below this line invalidates only the steps below it.
COPY src/ src/

# Tests are NOT run inside the image build, on purpose:
#  - CI already runs the full `./mvnw -B verify` on every push and pull request,
#    so running them again here would only make every deploy twice as slow;
#  - the integration tests start PostgreSQL with Testcontainers, which would need
#    a Docker daemon inside the Docker build.
# -DskipTests, not -Dmaven.test.skip: the test sources are still compiled, so a test that no
# longer matches the code fails the image build too. Running them is CI's job (see above).
RUN ./mvnw -B -ntp -DskipTests package

# Split the one fat jar into the four layers Spring Boot prepares for containers
# (dependencies, loader, snapshot dependencies, application). Renaming the jar to
# application.jar first keeps the extracted jar's name independent of the version.
# `-Djarmode=tools` replaced the old `-Djarmode=layertools` in Spring Boot 4.
RUN cp target/helpdesk-backend-*.jar application.jar \
	&& java -Djarmode=tools -jar application.jar extract --layers --destination extracted

# -----------------------------------------------------------------------------
# Stage 2: the image that actually ships.
# Only a Java runtime (JRE, no compiler) and the extracted layers. Nothing else
# from the build stage: no Maven, no ~/.m2 cache, no source code.
# -----------------------------------------------------------------------------
FROM eclipse-temurin:21.0.13.1_2-jre-alpine-3.24@sha256:5d7689f47d670aca766b9503a70bccc2d73b4eb9221ae8f714ae958313c4ce70

LABEL org.opencontainers.image.title="AI Helpdesk backend" \
	org.opencontainers.image.description="REST API of the AI Helpdesk" \
	org.opencontainers.image.source="https://github.com/viveksadhu9725/ai-helpdesk" \
	org.opencontainers.image.licenses="MIT"

# A normal user, so a break-in inside the container does not start as root.
#   -S  system account (no password, no ageing)   -H  no home directory
#   -s /sbin/nologin  nobody can open a shell as this user, not even with `su`
RUN addgroup -g 10001 -S helpdesk \
	&& adduser -u 10001 -S -G helpdesk -H -s /sbin/nologin helpdesk

WORKDIR /app

# One COPY per layer, in the order "changes least" to "changes most": a new build
# of unchanged dependencies reuses the first three layers and writes only the last.
# The files stay owned by root and readable by everyone, which is what matters here:
# the application can read its code and cannot write it, so nothing that gets in
# through the application can leave code behind for the next restart to run.
COPY --from=build /build/extracted/dependencies/ ./
COPY --from=build /build/extracted/spring-boot-loader/ ./
COPY --from=build /build/extracted/snapshot-dependencies/ ./
COPY --from=build /build/extracted/application/ ./

USER helpdesk:helpdesk

# The image is production-ready by default: the prod profile has no development
# fallbacks, so a container started without a database address stops and says so,
# instead of quietly trying localhost. Add demo data with "prod,demo".
ENV SPRING_PROFILES_ACTIVE=prod

# No port is fixed in the image, so one image serves whatever port a platform asks for.
# Hosting platforms set PORT and then check that something listens there; the application
# follows it, and SERVER_PORT still overrides both (see application.yml and ServerPortTest).
# EXPOSE only documents the local default - by itself it opens nothing.
EXPOSE 8080

# Is the application answering, and is its database reachable? /actuator/health
# returns {"status":"UP"} only when both are true, so grep for that instead of
# trusting the HTTP status alone. The request never leaves the container (127.0.0.1),
# and the endpoint returns a status and nothing else (`show-details: never`).
# start-period covers the whole start; during it a failing check does not count as a
# retry and the container reads as "starting", and the first success ends it early.
# 300 s because the measured worst case is a first start on a tenth of a CPU, which
# took 247 s: at the old 120 s the retries would have run out at 195 s and called a
# perfectly healthy container unhealthy. A genuinely dead one is still caught, just
# at 300 s + 5 x 15 s instead. The port is worked out exactly as the application
# works it out, so the check follows a port the platform chose.
HEALTHCHECK --interval=15s --timeout=5s --start-period=300s --retries=5 \
	CMD wget -q -O- "http://127.0.0.1:${SERVER_PORT:-${PORT:-8080}}/actuator/health" | grep -q '"status":"UP"'

# -XX:MaxRAMPercentage: the JVM reads the container's memory limit by itself
#   (UseContainerSupport, on by default), but its default heap is only 25% of it.
#   60% leaves room for the parts that live outside the heap (metaspace, thread
#   stacks, code cache) and fits a 512 MB container.
# -XX:+ExitOnOutOfMemoryError: stop instead of limping along, so the platform
#   restarts the container.
# -XX:TieredStopAtLevel=1: stop the JIT at the quick compiler and never start the
#   optimising one. On a tenth of a CPU the optimising compiler's own threads fight
#   the startup they exist to speed up, and a demo calls most methods far too few
#   times to earn that work back. Measured on --cpus 0.1 --memory 512m: five starts
#   without it took 375-545 s to answer UP, five with it took 198-247 s, and the two
#   ranges do not touch. Memory went from 310-324 MB to 272-280 MB too. The cost
#   is a lower ceiling on sustained throughput, which one 0.1-CPU instance never
#   reaches; deleting this one line gives it back.
# -Duser.timezone=UTC: timestamps in the logs match the ones in the database.
# Extra flags without rebuilding the image: set JAVA_TOOL_OPTIONS, which the JVM
# reads on its own. It can only ADD flags: the JVM reads it before the command line,
# so any of the four above wins over the same flag set there. Checked in this image:
# with JAVA_TOOL_OPTIONS=-XX:TieredStopAtLevel=4 the JVM still reports
# `TieredStopAtLevel = 1 {command line}`. Changing one of these four means editing
# this ENTRYPOINT.
ENTRYPOINT ["java", \
	"-XX:MaxRAMPercentage=60.0", \
	"-XX:+ExitOnOutOfMemoryError", \
	"-XX:TieredStopAtLevel=1", \
	"-Duser.timezone=UTC", \
	"-jar", "application.jar"]
