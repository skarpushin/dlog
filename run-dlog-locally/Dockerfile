FROM amazoncorretto:17.0.17-alpine3.22
LABEL maintainer="sergey.v.karpushin@gmail.com"

COPY "inputs/*" "/tmp/inputs/"

ARG HOST_UID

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
CMD ["java", "-jar", "/home/java/app.jar"]
