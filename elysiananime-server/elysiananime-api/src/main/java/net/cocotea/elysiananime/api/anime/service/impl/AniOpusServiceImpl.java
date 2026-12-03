package net.cocotea.elysiananime.api.anime.service.impl;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.convert.Convert;
import cn.hutool.core.img.ImgUtil;
import cn.hutool.core.io.FileUtil;
import cn.hutool.core.map.MapBuilder;
import cn.hutool.core.map.MapUtil;
import cn.hutool.core.text.CharPool;
import cn.hutool.core.text.StrPool;
import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.NumberUtil;
import cn.hutool.core.util.StrUtil;
import net.cocotea.elysiananime.api.anime.model.dto.*;
import net.cocotea.elysiananime.api.anime.model.po.AniMedia;
import net.cocotea.elysiananime.api.anime.model.po.AniOpus;
import net.cocotea.elysiananime.api.anime.model.po.AniTag;
import net.cocotea.elysiananime.api.anime.model.po.AniUserOpus;
import net.cocotea.elysiananime.api.anime.model.vo.AniOpusHomeVO;
import net.cocotea.elysiananime.api.anime.model.vo.AniOpusVO;
import net.cocotea.elysiananime.api.anime.model.vo.AniVideoVO;
import net.cocotea.elysiananime.api.anime.playback.AniPlaybackService;
import net.cocotea.elysiananime.api.anime.service.AniOpusService;
import net.cocotea.elysiananime.api.anime.service.AniTagService;
import net.cocotea.elysiananime.api.anime.service.AniUserOpusService;
import net.cocotea.elysiananime.common.enums.IsEnum;
import net.cocotea.elysiananime.common.enums.ReadStatusEnum;
import net.cocotea.elysiananime.common.model.ApiPage;
import net.cocotea.elysiananime.common.model.BusinessException;
import net.cocotea.elysiananime.common.model.FileInfo;
import net.cocotea.elysiananime.common.util.FileUploadUtils;
import net.cocotea.elysiananime.properties.FileProp;
import net.cocotea.elysiananime.util.LoginUtils;
import net.cocotea.elysiananime.util.ResUtils;
import org.noear.solon.annotation.Component;
import org.noear.solon.annotation.Inject;
import org.noear.solon.core.handle.UploadedFile;
import org.noear.solon.data.annotation.Tran;
import org.sagacity.sqltoy.dao.LightDao;
import org.sagacity.sqltoy.model.EntityQuery;
import org.sagacity.sqltoy.model.Page;
import org.sagacity.sqltoy.solon.annotation.Db;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.math.BigInteger;
import java.util.*;
import javax.imageio.ImageIO;

/**
 * 作品
 *
 * @author CoCoTea 572315466@qq.com
 * @since 1.2.1 2023-03-07
 */
@Component
public class AniOpusServiceImpl implements AniOpusService {
    private static final Logger log = LoggerFactory.getLogger(AniOpusServiceImpl.class);

    /**
     * 封面缩略图最大边长：超过按默认尺寸处理，避免被超大 w/h 拖垮内存
     */
    private static final int MAX_COVER_SIZE = 2000;
    private static final Color PLACEHOLDER_BG = new Color(0xF2, 0xF3, 0xF7);
    private static final Color PLACEHOLDER_FG = new Color(0xC7, 0xCB, 0xD6);

    @Db
    private LightDao lightDao;

    @Inject
    private ResUtils resUtils;

    @Inject
    private AniUserOpusService aniUserOpusService;

    @Inject
    private AniPlaybackService aniPlaybackService;

    @Inject
    private AniTagService aniTagService;

    @Inject
    private FileProp fileProp;

    @Override
    public boolean update(AniOpus aniOpus) {
        Long count = lightDao.update(aniOpus);
        return count > 0;
    }

    @Override
    public AniOpus loadById(BigInteger id) throws BusinessException {
        if (id == null) {
            throw new BusinessException("主键为空");
        }
        return lightDao.load(new AniOpus().setId(id));
    }

    @Override
    public AniOpus loadByNameCn(String nameCn) throws BusinessException {
        if (StrUtil.isBlank(nameCn)) {
            throw new BusinessException("名称为空");
        }
        Map<String, Object> map = MapUtil.newHashMap(1);
        map.put("nameCn", nameCn);
        AniOpus aniOpus = lightDao.findOne("ani_opus_findList", map, AniOpus.class);
        return Convert.convert(AniOpus.class, aniOpus);
    }

    @Override
    public ApiPage<AniOpusHomeVO> listByUser(AniOpusHomeDTO homeDTO) {
        BigInteger loginId = LoginUtils.loginId();
        // 作品主表查询
        Map<String, Object> mapDTO = BeanUtil.beanToMap(homeDTO);
        mapDTO.put("loginId", loginId);
        // 追番进度统一成 read_status 码值，兼容旧链接里的中文（未看/已看/正在观看）
        mapDTO.put("status", normalizeReadStatus(homeDTO.getStatus()));
        // 库里没有 is_follow 列，「追番」= ani_user_opus 有对应行
        Integer isFollow = homeDTO.getIsFollow();
        mapDTO.put("followFlag", Integer.valueOf(1).equals(isFollow) ? 1 : 0);
        mapDTO.put("unfollowFlag", Integer.valueOf(0).equals(isFollow) ? 1 : 0);
        Page<AniOpusHomeVO> page = lightDao.findPage(ApiPage.create(homeDTO), "ani_opus_listByUser", mapDTO, AniOpusHomeVO.class);
        for (AniOpusHomeVO row : page.getRows()) {
            fillUpdateState(row);
        }
        return ApiPage.rest(page);
    }

    /**
     * 「已看完」只看观看状态：read_status = 1 才算看完。
     * <p>
     * 不用 caughtUp / completedCount 反推：那样「在看」的连载番一旦追平当时的最后一集就会被算成已看完，
     * 而且手动标记「已看完」时进度行并不完整，反而打不出 ✓。
     *
     * @see <a href="doc/plan/playback-media-rework.md">playback-media-rework.md</a>
     */
    private void fillUpdateState(AniOpusHomeVO row) {
        int mediaCount = row.getMediaCount() == null ? 0 : row.getMediaCount();
        int mainMediaCount = row.getMainMediaCount() == null ? 0 : row.getMainMediaCount();
        int episodeTotal = NumberUtil.parseInt(row.getEpisodes(), 0);
        int totalCount = episodeTotal > 0 ? episodeTotal : (mainMediaCount > 0 ? mainMediaCount : mediaCount);
        row.setTotalEpisodes(totalCount);
        String latestKey = row.getMediaLatestKey();
        String lastKey = row.getLastEpisodeKey();
        // 看完正片后又看 SP 时 last_episode_key 会变成 SP 键，因此还要看最新正片集是否有看完的进度
        boolean caughtUp = StrUtil.isNotBlank(latestKey)
                && (latestKey.equals(lastKey) || Integer.valueOf(1).equals(row.getLatestEpisodeCompleted()));
        boolean started = StrUtil.isNotBlank(lastKey);
        row.setHasUpdate(!caughtUp && started ? 1 : 0);
        int readStatus = row.getReadStatus() == null ? 0 : row.getReadStatus();
        row.setIsCompleted(ReadStatusEnum.IS_READ.getCode().equals(readStatus) ? 1 : 0);
        if (StrUtil.isBlank(row.getEpisodesNewest())) {
            row.setEpisodesNewest(StrPool.DASHED);
        }
    }

    /**
     * 把请求里的追番进度归一成 read_status 码值：
     * 数字原样保留，中文按 {@link ReadStatusEnum} 的 desc / aliseName 转换，无法识别的丢弃。
     */
    private List<String> normalizeReadStatus(List<String> status) {
        if (status == null || status.isEmpty()) {
            return null;
        }
        List<String> result = new ArrayList<>(status.size());
        for (String item : status) {
            if (StrUtil.isBlank(item)) {
                continue;
            }
            String value = item.trim();
            if (NumberUtil.isNumber(value)) {
                result.add(value);
                continue;
            }
            for (ReadStatusEnum e : ReadStatusEnum.values()) {
                if (e.getDesc().equals(value) || e.getAliseName().equals(value)) {
                    result.add(String.valueOf(e.getCode()));
                    break;
                }
            }
        }
        return result.isEmpty() ? null : result;
    }

    @Override
    public boolean add(AniOpusAddDTO param) {
        AniOpus aniOpus = Convert.convert(AniOpus.class, param);
        Object save = lightDao.save(aniOpus);
        return save != null;
    }

    @Tran
    @Override
    public boolean deleteBatch(List<BigInteger> idList) {
        for (BigInteger s : idList) {
            delete(s);
        }
        return !idList.isEmpty();
    }

    @Override
    public boolean update(AniOpusUpdateDTO updateDTO) {
        AniOpus aniOpus = Convert.convert(AniOpus.class, updateDTO);
        Long count = lightDao.update(aniOpus);
        return count > 0;
    }

    @Override
    public ApiPage<AniOpusVO> listByPage(AniOpusPageDTO pageDTO) {
        Map<String, Object> beanDTO = BeanUtil.beanToMap(pageDTO.getAniOpus());
        Page<AniOpusVO> page = lightDao.findPage(ApiPage.create(pageDTO), "ani_opus_JOIN_findList", beanDTO, AniOpusVO.class);
        return ApiPage.rest(page);
    }

    @Override
    public boolean delete(BigInteger id) {
        AniOpus aniOpus = new AniOpus().setId(id).setIsDeleted(IsEnum.Y.getCode());
        return lightDao.update(aniOpus) > 0;
    }

    @Override
    public AniVideoVO getOpusMedia(BigInteger opusId) {
        AniOpus aniOpus = lightDao.loadEntity(AniOpus.class, new EntityQuery().names("ID").values(opusId));
        AniVideoVO vo = Convert.convert(AniVideoVO.class, aniOpus);
        AniUserOpus userOpus = aniUserOpusService.getByOpusIdAndUserId(opusId, LoginUtils.loginId());
        if (userOpus != null) {
            // 已点追番
            vo.setReadStatus(userOpus.getReadStatus());
            vo.setIsFollow(IsEnum.Y.getCode());
            vo.setIsShare(userOpus.getIsShare());
            vo.setLastEpisodeKey(userOpus.getLastEpisodeKey());
            vo.setLastMediaId(userOpus.getLastMediaId());
        } else {
            // 未点追番
            vo.setReadStatus(ReadStatusEnum.NOT_READ.getCode());
            vo.setIsFollow(IsEnum.N.getCode());
            vo.setIsShare(IsEnum.N.getCode());
        }
        // 读媒体索引，不再扫盘
        Map<String, Object> map = MapUtil.newHashMap(1);
        map.put("opusId", opusId);
        List<AniMedia> mediaRows = lightDao.find("ani_media_listByOpus", map, AniMedia.class);
        List<AniVideoVO.Media> mediaList = new ArrayList<>(mediaRows.size());
        for (AniMedia row : mediaRows) {
            mediaList.add(toMedia(row));
        }
        vo.setMediaList(mediaList);
        // 按集进度：集数网格的 ✓ 与进度条
        vo.setProgressMap(aniPlaybackService.progressMap(LoginUtils.loginId(), opusId));
        // 查找标签
        List<AniTag> tagList = aniTagService.findByOpusId(aniOpus.getId());
        vo.setAniTags(tagList);
        return vo;
    }

    private AniVideoVO.Media toMedia(AniMedia row) {
        return new AniVideoVO.Media()
                .setMediaId(row.getId())
                .setEpisodeKey(row.getEpisodeKey())
                .setEpisodeNo(row.getEpisodeNo())
                .setIsExtra(row.getEpisodeNo() == null ? 1 : 0)
                .setSortNo(row.getSortNo())
                .setDisplayName(row.getDisplayName());
    }

    @Override
    public Map<String, List<AniVideoVO.Media>> getMedias(File[] files) {
        List<AniVideoVO.Media> mediaList = new ArrayList<>(files == null ? 0 : files.length);
        // 非数字集数，一般是SP或者OVA
        List<AniVideoVO.Media> noSortMediaList = new ArrayList<>();
        if (files == null) {
            return MapBuilder.create(new HashMap<String, List<AniVideoVO.Media>>())
                    .put("mediaList", mediaList)
                    .put("noSortMediaList", noSortMediaList)
                    .build();
        }
        for (File file : files) {
            // 校验支持的媒体格式
            String[] split = file.getName().split("\\.");
            String suffix = split[split.length - 1];
            if (!fileProp.getMediaFileType().contains(suffix)) {
                continue;
            }

            // 重新拼接资源名称
            StringBuilder nameBuilder = new StringBuilder();
            for (int i = 0; i < split.length - 1; i++) {
                if (i >= split.length - 2) {
                    nameBuilder.append(split[i]);
                } else {
                    nameBuilder.append(split[i]).append(".");
                }
            }

            AniVideoVO.Media media = new AniVideoVO.Media()
                    .setEpisodes(nameBuilder.toString())
                    .setMediaType(suffix)
                    .setIsFolder(file.isDirectory() ? IsEnum.Y.getCode() : IsEnum.N.getCode());

            // 如果是集数那就排序，否则扔到最后面
            if (NumberUtil.isNumber(nameBuilder.toString())) {
                mediaList.add(media);
            } else {
                noSortMediaList.add(media);
            }
        }
        return MapBuilder.create(new HashMap<String,List<AniVideoVO.Media>>())
                .put("mediaList", mediaList)
                .put("noSortMediaList", noSortMediaList)
                .build();
    }

    @Override
    public List<AniOpus> getRssOpus(int rssStatus) {
        Map<String, Object> beanDTO = MapUtil.newHashMap(1);
        beanDTO.put("rssStatus", rssStatus);
        return lightDao.find("ani_opus_findList", beanDTO, AniOpus.class);
    }

    @Override
    public FileInfo uploadRes(BigInteger opusId, String filename) throws BusinessException {
        AniOpus opus = lightDao.load(new AniOpus().setId(opusId));
        return resUtils.saveRes(opus.getNameCn(), filename);
    }

    @Override
    public File getCover(String resName, Integer w, Integer h) throws BusinessException, IOException {
        int targetW = (w == null || w <= 0 || w > MAX_COVER_SIZE) ? 360 : w;
        int targetH = (h == null || h <= 0 || h > MAX_COVER_SIZE) ? 480 : h;

        // 封面缺失不是业务错误：直接给占位图，避免前端 <img> 收到 200 + JSON 显示破图
        if (StrUtil.isBlank(resName) || resName.contains("..")) {
            return placeholderCover(targetW, targetH);
        }

        File cover;
        try {
            cover = FileUtil.file(fileProp.getAnimationCoverSavePath(), resName);
        } catch (Exception e) {
            return placeholderCover(targetW, targetH);
        }
        if (!cover.exists() || cover.isDirectory()) {
            return placeholderCover(targetW, targetH);
        }

        File outputDir = FileUtil.file(cover.getParent() + FileUtil.FILE_SEPARATOR + "scale_cache");

        if (!outputDir.exists()) {
            boolean mkdir = outputDir.mkdirs();
            if (mkdir) {
                log.info("getCover >>>>> mkdir success, outputDir: {}", outputDir.getPath());
            }
        }

        if (w == null || h == null || w <= 0 || h <= 0) {
            return cover;
        }

        String scaleFilename = StrUtil.format("{}_{}_{}", w, h, cover.getName());
        File scaleFile = FileUtil.file(outputDir.getPath() + FileUtil.FILE_SEPARATOR + scaleFilename);

        if (scaleFile.exists()) {
            return scaleFile;
        }

        try {
            ImgUtil.scale(cover, scaleFile, w, h, null);
        } catch (Exception e) {
            // 源图损坏/格式不受支持时同样退回占位图，不要让首页整片封面都挂掉
            log.warn("getCover >>>>> 缩略图生成失败，使用占位图：{}，原因：{}", cover.getName(), e.getMessage());
            return placeholderCover(targetW, targetH);
        }
        return scaleFile;
    }

    /**
     * 生成（并缓存）缺失封面用的占位图：浅灰底 + 图片图标，尺寸跟随请求。
     * 同一个尺寸只画一次，写到封面目录的 scale_cache 下；目录不可写时退回临时目录。
     */
    private File placeholderCover(int w, int h) throws IOException {
        List<File> dirs = new ArrayList<>(2);
        if (StrUtil.isNotBlank(fileProp.getAnimationCoverSavePath())) {
            dirs.add(FileUtil.file(fileProp.getAnimationCoverSavePath(), "scale_cache"));
        }
        dirs.add(FileUtil.file(FileUtil.getTmpDir(), "ea-cover-placeholder"));

        IOException lastError = null;
        for (File dir : dirs) {
            File file = FileUtil.file(dir, "placeholder_" + w + "x" + h + ".png");
            if (file.exists()) {
                return file;
            }
            try {
                FileUtil.mkdir(dir);
                BufferedImage image = drawPlaceholder(w, h);
                if (ImageIO.write(image, "png", file)) {
                    return file;
                }
                lastError = new IOException("封面占位图写入失败：" + file.getPath());
            } catch (IOException e) {
                lastError = e;
            }
        }
        throw lastError == null ? new IOException("封面占位图生成失败") : lastError;
    }

    private BufferedImage drawPlaceholder(int w, int h) {
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(PLACEHOLDER_BG);
            g.fillRect(0, 0, w, h);

            float unit = Math.min(w, h) / 12f;
            int frameW = Math.round(unit * 5);
            int frameH = Math.round(unit * 4);
            int frameX = (w - frameW) / 2;
            int frameY = (h - frameH) / 2 - Math.round(unit * 0.3f);

            g.setColor(PLACEHOLDER_FG);
            g.setStroke(new BasicStroke(Math.max(2f, unit / 5f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.drawRoundRect(frameX, frameY, frameW, frameH, Math.round(unit), Math.round(unit));

            // 两个山尖，和前端内联 SVG 占位图保持同一套视觉
            Path2D mountain = new Path2D.Float();
            mountain.moveTo(frameX + frameW * 0.12f, frameY + frameH * 0.82f);
            mountain.lineTo(frameX + frameW * 0.36f, frameY + frameH * 0.44f);
            mountain.lineTo(frameX + frameW * 0.56f, frameY + frameH * 0.72f);
            mountain.lineTo(frameX + frameW * 0.70f, frameY + frameH * 0.54f);
            mountain.lineTo(frameX + frameW * 0.90f, frameY + frameH * 0.82f);
            g.draw(mountain);

            int sun = Math.round(unit * 0.6f);
            g.fillOval(frameX + Math.round(frameW * 0.16f), frameY + Math.round(frameH * 0.14f), sun, sun);
        } finally {
            g.dispose();
        }
        return image;
    }

    @Override
    public String uploadCover(BigInteger opusId, UploadedFile uploadedFile) throws BusinessException, IOException {
        if (opusId == null || uploadedFile == null || StrUtil.isBlank(uploadedFile.getName())) {
            throw new BusinessException("参数不完整");
        }
        AniOpus opus = loadById(opusId);
        if (opus == null || (opus.getIsDeleted() != null && opus.getIsDeleted() == 1)) {
            throw new BusinessException("作品不存在");
        }
        String saveName = IdUtil.objectId() + CharPool.UNDERLINE + uploadedFile.getName();
        String savePath = fileProp.getAnimationCoverSavePath();
        FileUtil.mkdir(savePath);
        File cover = FileUtil.file(savePath, saveName);
        uploadedFile.transferTo(cover);
        FileUploadUtils.validImage(cover);
        boolean updated = update(new AniOpus().setId(opusId).setCoverUrl(saveName));
        if (!updated) {
            throw new BusinessException("封面保存失败");
        }
        return saveName;
    }

}