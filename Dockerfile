FROM amazoncorretto:8
VOLUME /tmp
COPY target/heap-monitor-app-1.0-SNAPSHOT.jar heap-monitor-app.jar
ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar heap-monitor-app.jar"]