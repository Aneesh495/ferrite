FROM eclipse-temurin:21.0.13.1_2-jre-noble@sha256:db4cf61361c5cea7f09b6bbfecfc909f5be488e00f8fb03a17c4426df1e05a25
WORKDIR /opt/ferrite
COPY distribution/ /opt/ferrite/
COPY LICENSE /opt/ferrite/LICENSE
RUN install -d -m 0750 -o 10001 -g 10001 /var/lib/ferrite
USER 10001:10001
EXPOSE 8086
ENTRYPOINT ["/opt/ferrite/bin/ferrite"]
CMD ["--host", "0.0.0.0", "--data-dir", "/var/lib/ferrite"]
