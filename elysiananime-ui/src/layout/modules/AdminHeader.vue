<template>
  <el-header class="app-header">
    <!-- 左侧：品牌 + 折叠 + 面包屑 -->
    <div class="header-left">
      <div class="header-brand" @click="clickToGo('Home')">
        <img class="header-brand__logo" src="@/assets/svg-source/logo.png" alt="logo">
        <span class="header-brand__name">ElysianAnime</span>
      </div>
      <build-badge class="header-brand__badge"/>

      <span class="header-divider"/>

      <el-tooltip :content="store.state.isCollapseMenu ? '展开菜单' : '收起菜单'" placement="bottom">
        <span class="header-action" @click="setCollapseMenu">
          <el-icon :size="18">
            <expand v-if="store.state.isCollapseMenu"/>
            <fold v-else/>
          </el-icon>
        </span>
      </el-tooltip>

      <admin-breadcrumb class="header-breadcrumb"/>
    </div>

    <!-- 右侧：操作 + 用户 -->
    <div class="header-right">
      <el-tooltip content="系统工具（版本 / FFmpeg）" placement="bottom">
        <span class="header-action" @click="systemToolsVisible = true">
          <el-icon :size="18"><setting/></el-icon>
        </span>
      </el-tooltip>
      <el-tooltip content="返回首页" placement="bottom">
        <span class="header-action" @click="clickToGo('Home')">
          <el-icon :size="18"><house/></el-icon>
        </span>
      </el-tooltip>
      <el-tooltip content="全屏" placement="bottom">
        <span class="header-action" @click="doFullScreen">
          <el-icon :size="18"><full-screen/></el-icon>
        </span>
      </el-tooltip>

      <span class="header-divider"/>

      <el-dropdown trigger="click">
        <span class="header-user">
          <el-avatar shape="circle" :size="28" :src="avatar"/>
          <span class="header-user__name">{{ store.state.userInfo.nickname }}</span>
          <el-icon :size="12" class="header-user__caret"><arrow-down/></el-icon>
        </span>
        <template #dropdown>
          <el-dropdown-menu>
            <el-dropdown-item @click="clickToGo('UserCenterView')">个人中心</el-dropdown-item>
            <el-dropdown-item divided @click="doLogout">退出登录</el-dropdown-item>
          </el-dropdown-menu>
        </template>
      </el-dropdown>
    </div>
  </el-header>

  <system-tools-dialog v-model="systemToolsVisible"/>
</template>

<script setup lang="ts">
import {router} from "@/router";
import {useRoute} from "vue-router";
import {reqCommonFeedback} from "@/api/ApiFeedback";
import {loginInfo, logout} from "@/api/system/sys-login-api";
import {setUserInfo, useStore, setCollapseMenu} from "@/store";
import AdminBreadcrumb from "@/layout/modules/AdminBreadcrumb.vue";
import BuildBadge from "@/components/common/BuildBadge.vue";
import SystemToolsDialog from "@/layout/modules/SystemToolsDialog.vue";
import {onMounted, ref} from 'vue';
import default_avatar from '@/assets/svg-source/default-avatar.svg';

const store = useStore();
const route = useRoute();

const avatar = ref<any>(default_avatar);
/** 系统工具弹窗：版本信息 + FFmpeg 安装 */
const systemToolsVisible = ref<boolean>(false);

onMounted(() => {
  reqCommonFeedback(loginInfo(), (data: any) => setUserInfo(data));

  if (store.state.userInfo.avatar) {
    avatar.value = `api/system/user/getAvatar?avatar=${store.state.userInfo.avatar}`;
  }
});

/**
 * 点击跳转
 */
const clickToGo = (name: string) => {
  router.push({name: name});
}

/**
 * 退出登录
 */
const doLogout = () => {
  reqCommonFeedback(logout(), () => {
    setUserInfo({id: '', username: '', nickname: ''});
    // 清空标签，避免下一个登录的账号看到上一个账号留下的标签
    store.state.tabItems = [];
    router.push({name: 'Login', query: {redirect: route.name ? route.name.toString() : ''}});
  });
}

/**
 * 浏览器全屏
 */
const doFullScreen = () => {
  if (document.fullscreenElement) {
    document.exitFullscreen()
  } else {
    document.documentElement.requestFullscreen()
  }
}
</script>

<style scoped>
.app-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  height: 56px;
  padding: 0 16px;
  background: var(--ea-surface, #fff);
  border-bottom: 1px solid var(--ea-border, #EDEFF5);
  box-shadow: 0 1px 2px rgba(31, 35, 41, .04);
}

.header-left,
.header-right {
  display: flex;
  align-items: center;
  min-width: 0;
}

.header-left {
  gap: 10px;
  flex: 1;
}

.header-right {
  gap: 2px;
  flex-shrink: 0;
}

.header-brand {
  display: flex;
  align-items: center;
  gap: 8px;
  padding-right: 2px;
  cursor: pointer;
  user-select: none;
}

.header-brand__logo {
  width: 30px;
  height: 30px;
}

.header-brand__name {
  font-size: 16px;
  font-weight: 600;
  letter-spacing: .2px;
  color: var(--ea-text-1, #1F2329);
  white-space: nowrap;
}

.header-divider {
  width: 1px;
  height: 18px;
  margin: 0 4px;
  background: var(--ea-border, #EDEFF5);
  flex-shrink: 0;
}

/* 统一的图标按钮：32px 圆角方块，hover 出浅底 */
.header-action {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  border-radius: 6px;
  color: var(--ea-text-2, #6B7280);
  cursor: pointer;
  transition: background-color .15s, color .15s;
}

.header-action:hover {
  color: var(--el-color-primary);
  background: var(--el-fill-color-light);
}

.header-breadcrumb {
  min-width: 0;
  overflow: hidden;
  white-space: nowrap;
  margin-left: 2px;
}

.header-user {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 34px;
  padding: 0 8px 0 4px;
  border-radius: 8px;
  color: var(--ea-text-1, #1F2329);
  font-size: 13px;
  cursor: pointer;
  transition: background-color .15s;
}

.header-user:hover {
  background: var(--el-fill-color-light);
}

.header-user__name {
  max-width: 120px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.header-user__caret {
  color: var(--ea-text-3, #9CA3AF);
}

/* 窄屏收起面包屑与版本徽标，给操作区留空间 */
@media (max-width: 1200px) {
  .header-breadcrumb,
  .header-brand__badge {
    display: none;
  }
}
</style>
