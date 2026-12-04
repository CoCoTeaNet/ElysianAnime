package net.cocotea.elysiananime.api.anime.media;

import java.nio.file.Path;

/**
 * 一对可用的 ffmpeg / ffprobe 可执行文件。
 *
 * @param ffmpeg  ffmpeg 路径
 * @param ffprobe ffprobe 路径
 * @param version 版本号，未探测时为 null
 * @author CoCoTea
 * @since 3.4.0
 */
public record FfmpegTools(Path ffmpeg, Path ffprobe, String version) {
}
