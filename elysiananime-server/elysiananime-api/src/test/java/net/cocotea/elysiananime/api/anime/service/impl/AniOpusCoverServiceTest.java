package net.cocotea.elysiananime.api.anime.service.impl;

import net.cocotea.elysiananime.properties.FileProp;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.lang.reflect.Field;
import java.nio.file.Path;

/**
 * 封面接口兜底（不连库）。
 * <p>
 * 封面缺失以前抛 BusinessException，被全局过滤器转成 HTTP 200 + {"code":500}，
 * 前端 img 拿到 JSON 就成破图。现在统一返回占位图。
 *
 * @author CoCoTea
 * @since 3.3.2
 */
public class AniOpusCoverServiceTest {

    @TempDir
    Path tempDir;

    private AniOpusServiceImpl service;

    @BeforeEach
    public void setUp() throws Exception {
        service = new AniOpusServiceImpl();
        FileProp fileProp = new FileProp();
        fileProp.setAnimationCoverSavePath(tempDir.toString() + File.separator);
        Field field = AniOpusServiceImpl.class.getDeclaredField("fileProp");
        field.setAccessible(true);
        field.set(service, fileProp);
    }

    @Test
    public void blankResNameReturnsPlaceholderInsteadOfError() throws Exception {
        File cover = service.getCover("", 360, 480);
        Assertions.assertTrue(cover.exists());
        Assertions.assertEquals("placeholder_360x480.png", cover.getName());
        BufferedImage image = ImageIO.read(cover);
        Assertions.assertEquals(360, image.getWidth());
        Assertions.assertEquals(480, image.getHeight());
    }

    @Test
    public void missingFileReturnsPlaceholder() throws Exception {
        File cover = service.getCover("not-exist.jpg", 240, 320);
        Assertions.assertEquals("placeholder_240x320.png", cover.getName());
        Assertions.assertTrue(cover.exists());
    }

    @Test
    public void pathTraversalReturnsPlaceholder() throws Exception {
        // resName 来自网络参数，不能让它跳出封面目录
        File cover = service.getCover("../../../etc/passwd", 360, 480);
        Assertions.assertEquals("placeholder_360x480.png", cover.getName());
    }

    @Test
    public void existingCoverIsScaledAndCached() throws Exception {
        BufferedImage source = new BufferedImage(720, 960, BufferedImage.TYPE_INT_RGB);
        File sourceFile = new File(tempDir.toFile(), "real.png");
        Assertions.assertTrue(ImageIO.write(source, "png", sourceFile));

        File cover = service.getCover("real.png", 360, 480);
        Assertions.assertTrue(cover.exists());
        Assertions.assertEquals("360_480_real.png", cover.getName());
        // 第二次走缓存，返回同一个文件
        Assertions.assertEquals(cover.getPath(), service.getCover("real.png", 360, 480).getPath());
    }
}
