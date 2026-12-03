package net.cocotea.elysiananime.api.anime.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import cn.hutool.core.io.FileUtil;
import cn.hutool.core.util.RandomUtil;
import cn.hutool.core.util.StrUtil;
import com.alibaba.fastjson2.JSONObject;
import net.cocotea.elysiananime.api.anime.media.MediaScanner;
import net.cocotea.elysiananime.api.anime.media.MediaStreamer;
import net.cocotea.elysiananime.api.anime.model.dto.AniOpusAddDTO;
import net.cocotea.elysiananime.api.anime.model.dto.AniOpusHomeDTO;
import net.cocotea.elysiananime.api.anime.model.dto.AniOpusPageDTO;
import net.cocotea.elysiananime.api.anime.model.dto.AniOpusUpdateDTO;
import net.cocotea.elysiananime.api.anime.model.vo.AniOpusHomeVO;
import net.cocotea.elysiananime.api.anime.model.vo.AniOpusVO;
import net.cocotea.elysiananime.api.anime.model.vo.AniVideoVO;
import net.cocotea.elysiananime.api.anime.service.AniOpusService;
import net.cocotea.elysiananime.api.anime.service.AniSpiderService;
import net.cocotea.elysiananime.common.annotation.LogPersistence;
import net.cocotea.elysiananime.common.model.ApiPage;
import net.cocotea.elysiananime.common.model.ApiResult;
import net.cocotea.elysiananime.common.model.BusinessException;
import net.cocotea.elysiananime.common.model.FileInfo;
import net.cocotea.elysiananime.properties.FileProp;
import org.noear.solon.annotation.*;
import org.noear.solon.core.handle.DownloadedFile;
import org.noear.solon.core.handle.UploadedFile;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.math.BigInteger;
import java.util.List;

/**
 * 番剧作品接口
 *
 * @author CoCoTea
 */
@Mapping("/anime/opus")
@Controller
public class AniOpusController {

    @Inject
    private FileProp fileProp;

    @Inject
    private AniOpusService aniOpusService;

    @Inject
    private AniSpiderService aniSpiderService;

    @Inject
    private MediaScanner mediaScanner;

    /**
     * 上传作品资源
     *
     * @param opusId 作品ID
     * @return 路径
     */
    @LogPersistence
    @SaCheckRole(value = {"role:super:admin", "role:simple:admin"}, mode = SaMode.OR)
    @Post
    @Mapping("/{opusId}/uploadRes")
    public ApiResult<String> uploadRes(@Path("opusId") BigInteger opusId,
                                       @Param(value = "file", required = true) UploadedFile uploadedFile) throws BusinessException, IOException {
        String fileExtension = uploadedFile.getExtension();
        String fileName = uploadedFile.getName();

        if (!fileProp.getMediaFileType().contains(fileExtension)) {
            throw new BusinessException("目前只支持格式：" + fileProp.getMediaFileType());
        }

        FileInfo fileInfo = aniOpusService.uploadRes(opusId, (fileName + fileExtension));
        uploadedFile.transferTo(new File(fileInfo.getRealPath()));
        // 上传后按事件触发该作品的媒体扫描
        mediaScanner.scanOpusAsync(opusId, MediaScanner.SOURCE_UPLOAD);

        return ApiResult.ok(fileInfo.getFileName());
    }

    /**
     * 添加作品信息,来源是Bangumi
     *
     * @param obj {bgmUrl："地址",isCover:"是否覆盖"}
     * @return {@link ApiResult}
     */
    @Post
    @Mapping("/addOpusFromBangumi")
    public ApiResult<BigInteger> addOpusFromBangumi(@Body JSONObject obj) throws BusinessException {
        String bgmUrl = obj.getString("bgmUrl");
        if (StrUtil.isBlank(bgmUrl)) {
            throw new BusinessException("bgmUrl is empty");
        }
        Integer isCover = obj.getInteger("isCover");
        BigInteger id = aniSpiderService.addOpusFromBangumi(bgmUrl, isCover);
        return ApiResult.ok(id);
    }

    @SaCheckRole(value = {"role:super:admin", "role:simple:admin"}, mode = SaMode.OR)
    @Post
    @Mapping("add")
    public ApiResult<?> add(@Body AniOpusAddDTO param) throws BusinessException {
        boolean b = aniOpusService.add(param);
        return ApiResult.flag(b);
    }

    @LogPersistence
    @SaCheckRole(value = {"role:super:admin", "role:simple:admin"}, mode = SaMode.OR)
    @Mapping("/deleteBatch")
    public ApiResult<?> deleteBatch(@Body List<BigInteger> param) throws BusinessException {
        boolean b = aniOpusService.deleteBatch(param);
        return ApiResult.flag(b);
    }

    @SaCheckRole(value = {"role:super:admin", "role:simple:admin"}, mode = SaMode.OR)
    @Mapping("/update")
    public ApiResult<?> update(@Body AniOpusUpdateDTO param) throws BusinessException {
        boolean b = aniOpusService.update(param);
        return ApiResult.flag(b);
    }

    /**
     * 分页查询作品信息
     *
     * @param param {@link AniOpusPageDTO}
     * @return {@link AniOpusVO}
     */
    @SaCheckRole(value = {"role:super:admin", "role:simple:admin", "bangumi:rss:subscriber"}, mode = SaMode.OR)
    @Mapping("/listByPage")
    public ApiResult<ApiPage<AniOpusVO>> listByPage(@Body AniOpusPageDTO param) throws BusinessException {
        ApiPage<AniOpusVO> r = aniOpusService.listByPage(param);
        return ApiResult.ok(r);
    }

    /**
     * 查找作品，并关联用户
     *
     * @param homeDTO {@link AniOpusHomeDTO}
     * @return {@link AniOpusHomeVO}
     */
    @Mapping("/listByUser")
    public ApiResult<ApiPage<AniOpusHomeVO>> listByUser(@Body AniOpusHomeDTO homeDTO) throws BusinessException {
        // 状态的码值/中文归一化统一在 service 里做：controller 再把结果置空会丢掉数字码值，
        // 导致页签传 "1"/"2" 时筛选条件被跳过、返回全部番剧
        ApiPage<AniOpusHomeVO> r = aniOpusService.listByUser(homeDTO);
        return ApiResult.ok(r);
    }

    /**
     * 获取作品详情
     *
     * @param opusId 作品ID
     * @return {@link AniVideoVO}
     */
    @Get
    @Mapping("/getOpusMedia/{opusId}")
    public ApiResult<AniVideoVO> getOpusMedia(@Path("opusId") BigInteger opusId) throws BusinessException {
        return ApiResult.ok(aniOpusService.getOpusMedia(opusId));
    }

    /**
     * 获取封面；resName 为空或文件已丢失时返回统一占位图（HTTP 200 + image/png），
     * 不再抛业务异常，否则前端会拿到 200 + JSON 显示成破图。
     */
    @Get
    @Mapping("/cover")
    public DownloadedFile getCover(@Param(value = "resName", required = false) String resName,
                                   @Param(required = false) Integer w,
                                   @Param(required = false) Integer h) throws BusinessException, IOException {
        File cover = aniOpusService.getCover(resName, w, h);
        return new DownloadedFile(cover);
    }

    /**
     * 上传作品封面
     *
     * @param opusId       作品ID
     * @param uploadedFile 封面文件
     * @return 保存后的封面文件名
     */
    @SaCheckRole(value = {"role:super:admin", "role:simple:admin"}, mode = SaMode.OR)
    @Post
    @Mapping("/cover/upload")
    public ApiResult<String> uploadCover(@Param("opusId") BigInteger opusId,
                                         @Param("file") UploadedFile uploadedFile) throws BusinessException, IOException {
        return ApiResult.ok(aniOpusService.uploadCover(opusId, uploadedFile));
    }

    @Get
    @Mapping("/getBackground")
    public DownloadedFile getBackground(@Param(value = "resName") String resName) throws BusinessException, FileNotFoundException {
        String fullPath = fileProp.getBackgroundPath();
        File bgFile = null;
        if (StrUtil.isNotBlank(resName)) {
            // 指定背景
            fullPath += resName;
            bgFile = FileUtil.file(fullPath);
            if (!bgFile.exists()) {
                throw new BusinessException("文件不存在");
            }
        } else {
            // 随机背景
            File file = FileUtil.file(fullPath);
            if (file.exists() && file.isDirectory()) {
                List<File> files = FileUtil.loopFiles(file);
                bgFile = files.get(RandomUtil.randomInt(0, files.size() - 1));
            }
        }
        assert bgFile != null;
        return new DownloadedFile(bgFile);
    }

}
