# ============================================
# ElysianAnime 运行镜像
# 前置条件：release/elysiananime.jar 已构建完成（内置前端静态资源）
# 配置文件通过 docker-compose volumes 挂载到 /app/conf
# ============================================
FROM docker.1ms.run/library/eclipse-temurin:21-jre-alpine

# ffmpeg 用于内封字幕抽取与兼容链路（转封装/转码）。
# 装在 PATH 里即可，后端 FfmpegInstaller 找不到配置目录下的静态构建时会直接用系统的，
# 部署完就是「已就绪」，不必再在界面里下载 100MB 静态包。
# 不想要这部分体积时，改用 --build-arg WITH_FFMPEG=false。
# 官方源在国内极慢（光装 curl 就要三分钟），构建期换成阿里云镜像。
ARG WITH_FFMPEG=true
RUN sed -i 's#dl-cdn.alpinelinux.org#mirrors.aliyun.com#g' /etc/apk/repositories \
    && apk add --no-cache curl \
    && if [ "$WITH_FFMPEG" = "true" ]; then apk add --no-cache ffmpeg; fi

ENV TZ=Asia/Shanghai
WORKDIR /app

COPY release/elysiananime.jar ./elysiananime.jar

VOLUME ["/app/logs", "/app/files", "/app/conf"]
EXPOSE 8088

CMD ["java", "-jar", "./elysiananime.jar", "--config.add=./conf/app.yml"]
