FROM amazoncorretto:17.0.17-alpine3.22
LABEL maintainer="sergey.v.karpushin@gmail.com"

# DLOG_VERSION is stamped by release-to-dockerhub.sh; labels are shown on Docker Hub
ARG DLOG_VERSION
LABEL org.opencontainers.image.title="dlog" \
      org.opencontainers.image.description="DLog - Distributed Logging backend and WebUI" \
      org.opencontainers.image.version=${DLOG_VERSION} \
      org.opencontainers.image.source=https://github.com/skarpushin/dlog \
      org.opencontainers.image.licenses=Apache-2.0

# Everything in inputs/ is copied into the image, including inputs/netty-config.json,
# which ends up as /home/java/netty-config.json next to app.jar (WORKDIR). That baked-in
# file is the deployer-facing default of the log-ingestion server (port 4223, demo user
# client/123); deployments customize it at run time - see README.md,
# "Deploying from the Docker Hub image" > "Customizing the log ingestion config".
COPY "inputs/*" "/tmp/inputs/"

ARG HOST_UID=1000

RUN adduser -u $HOST_UID --disabled-password --gecos "" java && \
    mv /tmp/inputs/* /home/java/ && \
    mkdir /home/java/log-data && \
    chown -R java:java /home/java && \
    chmod 0500 /home/java/app.jar

USER java
WORKDIR /home/java
EXPOSE 8080
EXPOSE 4223

ENV TZ=UTC
# Explicit memory bounds instead of the JVM defaults (25% of container RAM for heap): on a 2GB
# Fargate task the default ~512MB heap made utilization look like a runaway until it plateaued.
# 40% heap + capped direct memory (Netty ingestion buffers) keep total JVM usage predictable;
# deployments can still override via JAVA_TOOL_OPTIONS.
# What these flags mean and how to recalculate them for other task sizes:
# README-server.md, "Sizing the deployment for the expected workload"
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=40 -XX:MaxDirectMemorySize=256m"
CMD ["java", "-jar", "/home/java/app.jar"]
