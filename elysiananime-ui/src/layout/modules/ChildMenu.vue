<template>
  <template v-for="item in menuList" :key="item.id">

    <template v-if="item.menuType === 1 || item.menuType === 0">
      <el-sub-menu v-if="hasChildren(item)" :index="item.id">
        <template #title>
          <el-icon>
            <component :is="item.iconPath"></component>
          </el-icon>
          <span>{{ item.menuName }}</span>
        </template>
        <!-- 递归渲染子菜单 -->
        <child-menu :menu-list="item.children ? item.children : []"/>
      </el-sub-menu>

      <el-menu-item v-if="!hasChildren(item)" @click="onClickMenu(item)" :index="item.id">
        <el-icon>
          <component :is="item.iconPath"></component>
        </el-icon>
        <template #title>
          <span>{{ item.menuName }}</span>
        </template>
      </el-menu-item>
    </template>

  </template>
</template>

<script lang="ts" setup>
import {router} from "@/router";
import {useStore} from "@/store";

defineProps<{
  menuList: MenuModel[]
}>();

const store = useStore();

const hasChildren = (m: MenuModel) => {
  return m.children && m.children.length > 0;
}

const onClickMenu = (item: any) => {
  if (item.isExternalLink == 1) {
    window.open(item.routerPath, '_blank');
  } else {
    // 标签由 AdminTab 监听路由变化统一添加，这里不再重复写
    router.push({path: item.routerPath});
  }
}
</script>

<style lang="css">
/* 菜单项：颜色过渡 + 主色浅底，去掉旧的灰色块与 padding 跳变 */
.el-menu-item,
.el-sub-menu__title {
  position: relative;
  transition: background-color .18s ease, color .18s ease;
}

.el-menu-item:hover,
.el-sub-menu__title:hover {
  background-color: var(--el-color-primary-light-9);
  color: var(--el-color-primary);
}

.el-menu-item.is-active {
  color: var(--el-color-primary);
  background-color: var(--el-color-primary-light-9);
  font-weight: 600;
}

/* 左侧竖条指示器，折叠时也保留 */
.el-menu-item.is-active::before {
  content: "";
  position: absolute;
  left: 0;
  top: 50%;
  transform: translateY(-50%);
  width: 3px;
  height: 18px;
  border-radius: 0 3px 3px 0;
  background-color: var(--el-color-primary);
}

/* 折叠态图标居中，避免宽度过渡时图标偏左 */
.el-menu--collapse .el-menu-item.is-active::before {
  display: none;
}
</style>
