FROM eclipse-temurin:25.0.5.1_2-jre-noble

ARG TARGETPLATFORM
ARG JAR_FILE=server/build/Suwayomi-Server-*.jar
ARG KCEF_RELEASE_URL

RUN apt-get update && \
    apt-get -y install -y curl gettext-base unzip tini ca-certificates p11-kit && \
    /usr/bin/p11-kit extract --format=java-cacerts --filter=certificates --overwrite --purpose server-auth $JAVA_HOME/lib/security/cacerts && \
    apt-get clean && \
    rm -rf /var/lib/apt/lists/*

COPY docker/scripts/kcef_download.sh /root/kcef_download.sh

RUN --mount=type=secret,id=github_token \
    apt-get update && \
    apt-get -y install --no-install-recommends -y libxss1 libxext6 libxrender1 libxcomposite1 libxdamage1 libxkbcommon0 libxtst6 libxcursor1 \
        libglib2.0-0t64 libnss3 libdbus-1-3 libpango-1.0-0 libcairo2 libasound2t64 \
        libatk-bridge2.0-0t64 libcups2t64 libdrm2 libgbm1 libegl1 xvfb \
        libvulkan1 mesa-vulkan-drivers libgl1-mesa-dri libegl-mesa0 \
        fonts-arphic-ukai fonts-arphic-uming fonts-ipafont-mincho fonts-ipafont-gothic fonts-unfonts-core \
        curl jq gawk findutils && \
    /root/kcef_download.sh "$KCEF_RELEASE_URL" "$TARGETPLATFORM" && \
    apt-get clean && \
    rm -rf /var/lib/apt/lists/*

RUN userdel -r ubuntu && \
    groupadd --gid 1000 suwayomi && \
    useradd  --uid 1000 --gid suwayomi --no-log-init -G audio,video suwayomi && \
    mkdir -p /home/suwayomi/.local/share/Tachidesk && \
    if command -v Xvfb; then \
      mkdir /tmp/.X11-unix && chmod 1777 /tmp/.X11-unix; \
    fi

COPY docker/scripts/create_server_conf.sh /home/suwayomi/create_server_conf.sh
COPY docker/scripts/startup_script.sh /home/suwayomi/startup_script.sh
COPY ${JAR_FILE} /home/suwayomi/startup/tachidesk_latest.jar
COPY server/src/main/resources/custom-webui/ /home/suwayomi/custom-webui/

RUN chmod 777 -R /home/suwayomi && \
    chown -R suwayomi:suwayomi /home/suwayomi

LABEL maintainer="vargr59" \
      org.opencontainers.image.title="Suwayomi Server (patched)" \
      org.opencontainers.image.description="Suwayomi Server with scrollbar stub fix for WebView extensions" \
      org.opencontainers.image.licenses="MPL-2.0"

ENV HOME=/home/suwayomi
ENV MALLOC_ARENA_MAX=2 \
    JDK_JAVA_OPTIONS="-XX:TrimNativeHeapInterval=60000 -XX:G1PeriodicGCInterval=300000 -XX:MaxHeapFreeRatio=30 -XX:MinHeapFreeRatio=10"
WORKDIR /home/suwayomi
USER suwayomi
EXPOSE 4567

ENTRYPOINT ["tini", "--"]
CMD ["/home/suwayomi/startup_script.sh"]
