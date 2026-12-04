<template>
  <el-row align="middle" class="header-row">
    <!-- LOGO -->
    <el-col :span="20">
      <el-space class="logo">
        <img src="@/assets/svg-source/logo.png" style="width: 36px;margin-right: 3px" alt="login-logo">
        <el-text tag="i" size="large">ElysianAnime</el-text>
        <build-badge/>
        <el-button link @click="setCollapseMenu">
          <template #icon>
            <el-icon class="mouse-over right-item" :size="iconSize">
              <expand v-if="store.state.isCollapseMenu" />
              <fold v-else />
            </el-icon>
          </template>
        </el-button>
        <admin-tab />
      </el-space>
    </el-col>

    <!-- 用户信息 -->
    <el-col :span="4">
      <el-row :gutter="10" justify="end" align="middle">
        <el-icon class="mouse-over" :size="iconSize-5" title="系统工具（版本 / FFmpeg）"
                 @click="systemToolsVisible = true">
          <setting/>
        </el-icon>
        <el-icon class="mouse-over" :size="iconSize-5" @click="clickToGo('Home')">
          <house />
        </el-icon>
        <el-icon class="mouse-over" :size="iconSize-5" @click="doFullScreen">
          <full-screen />
        </el-icon>
        <el-dropdown>
          <span class="mouse-over">
            <el-space>
              <el-text>{{store.state.userInfo.nickname}}</el-text>
              <el-avatar shape="square" :src="avatar" />
            </el-space>
          </span>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item @click="clickToGo('UserCenterView')">个人中心</el-dropdown-item>
              <el-dropdown-item divided @click="doLogout">退出登录</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </el-row>
    </el-col>
  </el-row>

  <system-tools-dialog v-model="systemToolsVisible"/>
</template>

<script setup lang="ts">
import {router} from "@/router";
import {useRoute} from "vue-router";
import {reqCommonFeedback} from "@/api/ApiFeedback";
import {loginInfo, logout} from "@/api/system/sys-login-api";
import {setUserInfo, useStore, setCollapseMenu} from "@/store";
import AdminTab from "@/layout/modules/AdminTab.vue";
import BuildBadge from "@/components/common/BuildBadge.vue";
import SystemToolsDialog from "@/layout/modules/SystemToolsDialog.vue";
import {onMounted, ref} from 'vue';
import default_avatar from '@/assets/svg-source/default-avatar.svg';

const store = useStore();
const route = useRoute();

const iconSize = ref<number>(24);
const avatar = ref<any>(default_avatar);
/** 系统工具弹窗：版本信息 + FFmpeg 安装 */
const systemToolsVisible = ref<boolean>(false);

onMounted(() => {
  reqCommonFeedback(loginInfo(), (data:any) => setUserInfo(data));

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
    router.push({name: 'Login', query: {redirect: route.name ? route.name.toString() : ''}});
  });
}

/**
 * 浏览器全屏
 */
const doFullScreen = (event: { exitFullscreen: () => void; }) => {
  // 点击切换全屏模式
  if (document.fullscreenElement) {
    document.exitFullscreen()
  } else {
    document.documentElement.requestFullscreen()
  }
}
</script>

<style>
.header-row {
  height: 63px;
  border-radius: 4px;
  padding: 3px 0;
}

.mouse-over {
  cursor: pointer;
  padding: 0 3px;
}
</style>
