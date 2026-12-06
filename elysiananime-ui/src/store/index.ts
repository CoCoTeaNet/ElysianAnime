import {InjectionKey} from 'vue';
import {createStore, Store, useStore as baseUseStore} from 'vuex';
// @ts-ignore
import md5 from 'js-md5';
import {router} from "@/router";

export interface State {
    // 用户信息
    userInfo: UserModel,
    // 是否折叠菜单
    isCollapseMenu: boolean,
    tabItems: TabItem[],
    // 是否胖屏显示
    isFullScreen: boolean,
    // 当前页面刷新计数：变化时 AdminLayout 会重建 router-view，实现「刷新当前页」
    refreshKey: number
}

export const key: InjectionKey<Store<State>> = Symbol()

export const store = createStore<State>({
    state: {
        userInfo: {
            id: '',
            username: '',
            nickname: '',
            token: '',
            loginStatus: false,
            avatar: '',
            origin: '',
            menuList: []
        },
        isCollapseMenu: false,
        tabItems: [],
        isFullScreen: getFullScreen(),
        refreshKey: 0
    }
})

// 定义自己的 `useStore` 组合式函数
export function useStore() {
    return baseUseStore(key)
}

/** 首页标签常驻，不可关闭 */
export const HOME_TAB_URL = '/admin/home';

const homeTab = (): TabItem => ({
    name: '首页',
    id: md5(HOME_TAB_URL),
    isActive: false,
    url: HOME_TAB_URL
});

/** 保证首页标签始终存在 */
function withHomeTab(list: TabItem[]): TabItem[] {
    if (!list.some(item => item.url === HOME_TAB_URL)) {
        list.unshift(homeTab());
    }
    return list;
}

/**
 * 关闭标签。
 * 只有关掉的是当前页才跳转，并且优先落到右邻居，没有右邻居再取左邻居——
 * 关掉一个后台标签却被弹去别处，是旧实现的体验问题。
 */
export function removeTabItem(id: string) {
    const list = store.state.tabItems;
    const index = list.findIndex(item => item.id === id);
    if (index < 0) return;

    const target = list[index];
    if (target.url === HOME_TAB_URL) return;

    list.splice(index, 1);
    if (list.length === 0) {
        initTabItems();
        return;
    }
    if (!target.isActive) return;

    const next = list[index] || list[index - 1];
    if (!next) return;
    list.forEach(item => item.isActive = item.id === next.id);
    router.push({path: next.url || HOME_TAB_URL}).catch(() => undefined);
}

export function addTabItem(tab: TabItem) {
    if (!tab.url) return;
    tab.id = md5(tab.url);
    const list = store.state.tabItems;
    const exist = list.find(item => item.id === tab.id);
    if (exist) {
        // 同一路由重复进入时只更新标题与选中态，不新增标签
        if (tab.name) exist.name = tab.name;
        list.forEach(item => item.isActive = item.id === tab.id);
        return;
    }
    list.forEach(item => item.isActive = false);
    tab.isActive = true;
    list.push(tab);
}

/**
 * 关闭除指定标签以外的全部标签
 */
export function closeOtherTabs(id: string) {
    const keep = store.state.tabItems.find(item => item.id === id);
    const list = keep ? withHomeTab([keep]) : [homeTab()];
    const activeId = keep ? keep.id : list[0].id;
    list.forEach(item => item.isActive = item.id === activeId);
    store.state.tabItems = list;
    const active = list.find(item => item.isActive);
    if (active?.url) {
        router.push({path: active.url}).catch(() => undefined);
    }
}

/**
 * 关闭全部标签，回到首页
 */
export function closeAllTabs() {
    store.state.tabItems = [homeTab()];
    store.state.tabItems[0].isActive = true;
    router.push({path: HOME_TAB_URL}).catch(() => undefined);
}

/**
 * 重建当前页面（保留标签，不清空状态）
 */
export function refreshCurrentView() {
    store.state.refreshKey += 1;
}

export function updateTabItem(newUrl: string, newTitle: string) {
    let newId = md5(newUrl);
    store.state.tabItems.forEach((item: TabItem) => {
        if (item.id == newId) {
            item.name = newTitle;
            return true;
        }
    });
}

export function initTabItems() {
    store.state.tabItems = [homeTab()];
    store.state.tabItems[0].isActive = true;
    router.push({path: HOME_TAB_URL}).catch(() => undefined);
}

/**
 * 设置用户信息
 * @param v 用户模型
 */
export function setUserInfo(info: UserModel) {
    store.state.userInfo = info;
    localStorage.setItem("userInfo", JSON.stringify(info));
}

/**
 * 清除登录 token（内存与本地缓存）
 * 服务端判定 token 失效时调用，避免后续请求继续携带旧 token
 */
export function clearLoginToken() {
    store.state.userInfo.token = '';
    localStorage.removeItem("userInfo");
}

/**
 * 更新用户信息
 * 不包括菜单
 * @param v 用户模型
 */
export function updateUserInfo(v: UserModel) {
    v.menuList = store.state.userInfo.menuList;
    v.loginStatus = store.state.userInfo.loginStatus;
    v.token = store.state.userInfo.token;
    setUserInfo(v);
}

/**
 * 设置是否折叠菜单
 */
export function setCollapseMenu() {
    store.state.isCollapseMenu = !store.state.isCollapseMenu;
}

export function updateCollapseMenu(flag: boolean) {
    store.state.isCollapseMenu = flag;
}

/**
 * 设置胖屏状态
 */
export function setFullScreen() {
    let flag: boolean = !store.state.isFullScreen;
    store.state.isFullScreen = flag;
    localStorage.setItem("isFullScreen", String(flag));
}

function getFullScreen(): boolean {
    let value = localStorage.getItem("isFullScreen");
    let flag: boolean = true;
    if (value) {
        flag = ('false' !== value);
    }
    console.log(`value=${value},flag=${flag}`);
    return flag;
}