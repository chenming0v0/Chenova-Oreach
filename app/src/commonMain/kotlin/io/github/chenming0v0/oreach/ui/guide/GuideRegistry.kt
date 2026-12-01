// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.guide

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/** 引导按界面分开登记；一个界面第一次打开时播放它自己的那一段。 */
enum class GuideScreen(val key: String) {
    WELCOME("welcome"),
    HOME("home"),
    SHELL("shell"),
    DEVICE("device"),
    ALL_DEVICES("all"),
    SERVERS("servers"),
    ASSIST("assist"),
    ME("me"),
    SESSION("session"),
    FAVORITES("favorites"),
    SETTINGS("settings"),
    REMOTE("remote"),
}

/** 讲到弹窗 / 菜单里的内容时，引导替用户打开的场景。 */
enum class GuideScene {
    LOGIN,
    PICK_ROUTE,
    ROUTE,
    ACCOUNT,
    CONTROL_CENTER,
}

enum class GuideSide { BOTTOM, TOP, LEFT, RIGHT, INSIDE }

data class GuideStep(
    val id: String,
    val targetId: String,
    val title: String,
    val textPhone: String,
    val textDesktop: String? = null,
    val scene: GuideScene? = null,
    val side: GuideSide? = null,
    val keep: Boolean = false,
    /** 第一步找不到可圈控件时，整段引导先不播。 */
    val need: Boolean = false,
    /** true 只在已登录时出现，false 只在未登录时出现，null 不区分。 */
    val requiresSigned: Boolean? = null,
    /** 只在仅登录了 Tailscale 时出现。 */
    val tailscaleOnly: Boolean = false,
    /** 仅登录 Tailscale 时，这一步被替换掉。 */
    val replacedByTailscaleOnly: Boolean = false,
) {
    fun text(isPhone: Boolean): String = if (isPhone) textPhone else textDesktop ?: textPhone
}

/** 各界面里比较稳定的控件 id，宿主注册引导目标时直接引用。 */
object GuideTargetIds {
    const val WELCOME_LOGIN = "welcome.login"
    const val LOGIN_OFFICIAL = "login.official"
    const val LOGIN_SERVER = "login.server"
    const val LOGIN_TS = "login.ts"

    const val HOME_DEVICE_CARD = "device.card"
    const val HOME_DEVICE_META = "device.card.meta"
    const val HOME_FILTER = "devices.filter"
    const val NAV_ASSIST = "nav.assist"
    const val NAV_SERVERS = "nav.servers"
    const val NAV_ME = "nav.me"

    const val SHELL_DEVICES = "side.devices"
    const val SHELL_ASSIST = "side.assist"
    const val SHELL_SERVERS = "side.servers"
    const val SHELL_ACTIONS = "titlebar.actions"

    const val DEVICE_CONNECT = "device.connect"
    const val PICK_GROUP = "pick.group"
    const val PICK_SELECTED = "pick.selected"
    const val PICK_CONNECT = "pick.connect"
    const val DEVICE_TOOLS = "device.tools"
    const val DEVICE_MORE = "device.more"
    const val ALL_DEVICE_ROW = "all.row"

    const val SERVERS_DEFAULT = "servers.default"
    const val SERVERS_LOGIN = "servers.login"
    const val SERVERS_ADD = "servers.add"
    const val ROUTE_AUTO = "route.auto"
    const val ROUTE_OFFICIAL = "route.official"
    const val ROUTE_SERVER = "route.server"
    const val ROUTE_TS = "route.ts"

    const val ASSIST_FIELD = "assist.field"
    const val ASSIST_RECENT = "assist.recent"
    const val ASSIST_HOST = "assist.host"
    const val ASSIST_REFRESH = "assist.refresh"
    const val ASSIST_TOGGLE = "assist.toggle"
    const val ASSIST_TS_ONLY = "assist.tsOnly"

    const val ME_HEAD = "me.head"
    const val ME_SCAN = "me.scan"
    const val ME_GUIDE = "me.guide"
    const val ACCOUNT_ROWS = "account.rows"
    const val ACCOUNT_DISPLAY = "account.display"

    const val SESSION_NET = "session.net"
    const val SESSION_STATS = "session.stats"
    const val SESSION_CC = "session.cc"
    const val CC_ROUTE = "cc.route"
    const val CC_IMAGE = "cc.image"
    const val CC_MIN = "cc.min"
}

/** 每段引导的步骤，文案逐字来自「注意事项」第 4 节。 */
private val TOURS: Map<GuideScreen, List<GuideStep>> = mapOf(
    GuideScreen.WELCOME to listOf(
        GuideStep(
            id = "welcome-1",
            targetId = GuideTargetIds.WELCOME_LOGIN,
            title = "从登录开始",
            textPhone = "有三种登录方式，用一种就行，也可以都登录。",
            need = true,
        ),
        GuideStep(
            id = "welcome-2",
            targetId = GuideTargetIds.LOGIN_OFFICIAL,
            title = "官方账号",
            textPhone = "永久免费的公益服务，只负责打洞，打不通时不会中转。",
            scene = GuideScene.LOGIN,
        ),
        GuideStep(
            id = "welcome-3",
            targetId = GuideTargetIds.LOGIN_SERVER,
            title = "自己的服务器",
            textPhone = "自己部署的服务器自带中继，打洞失败会自动改走中转。",
            scene = GuideScene.LOGIN,
        ),
        GuideStep(
            id = "welcome-4",
            targetId = GuideTargetIds.LOGIN_TS,
            title = "Tailscale",
            textPhone = "在应用里直接接入你的 Tailnet，不用另装 Tailscale 客户端。",
            scene = GuideScene.LOGIN,
            keep = true,
        ),
    ),
    GuideScreen.HOME to listOf(
        GuideStep(
            id = "home-1",
            targetId = GuideTargetIds.HOME_DEVICE_CARD,
            title = "你的设备",
            textPhone = "登录了同一个账号的设备都会出现在这里，点一台进入设备页。",
            need = true,
        ),
        GuideStep(
            id = "home-2",
            targetId = GuideTargetIds.HOME_DEVICE_META,
            title = "账号标签",
            textPhone = "标签是这台设备绑定的账号，连接时走这些账号的线路。",
        ),
        GuideStep(
            id = "home-3",
            targetId = GuideTargetIds.HOME_FILTER,
            title = "筛选",
            textPhone = "设备多了，可以只看某一种账号名下的。",
        ),
        GuideStep(
            id = "home-4",
            targetId = GuideTargetIds.NAV_ASSIST,
            title = "远程协助",
            textPhone = "帮别人或让别人帮你时来这里，用设备 ID 和验证码连接。",
        ),
        GuideStep(
            id = "home-5",
            targetId = GuideTargetIds.NAV_SERVERS,
            title = "服务器",
            textPhone = "默认线路和三种账号的登录都在这里。",
        ),
        GuideStep(
            id = "home-6",
            targetId = GuideTargetIds.NAV_ME,
            title = "我的",
            textPhone = "账号、扫一扫和设置在这里。",
        ),
    ),
    GuideScreen.SHELL to listOf(
        GuideStep(
            id = "shell-1",
            targetId = GuideTargetIds.SHELL_DEVICES,
            title = "我的设备",
            textPhone = "你名下的设备都在这里，绿点表示在线，点一台看它的画面。",
            side = GuideSide.RIGHT,
        ),
        GuideStep(
            id = "shell-2",
            targetId = GuideTargetIds.SHELL_ASSIST,
            title = "开始协助",
            textPhone = "帮别人或让别人帮你时来这里，用设备 ID 和验证码连接。",
            side = GuideSide.RIGHT,
        ),
        GuideStep(
            id = "shell-3",
            targetId = GuideTargetIds.SHELL_SERVERS,
            title = "线路与登录",
            textPhone = "默认线路和三种账号的登录都在这里。",
            side = GuideSide.RIGHT,
        ),
        GuideStep(
            id = "shell-4",
            targetId = GuideTargetIds.SHELL_ACTIONS,
            title = "右上角",
            textPhone = "手机作副屏、通知、账号和菜单都在这里。",
        ),
    ),
    GuideScreen.DEVICE to listOf(
        GuideStep(
            id = "device-1",
            targetId = GuideTargetIds.DEVICE_CONNECT,
            title = "开始远控",
            textPhone = "点这里连接这台设备，连接前先选一条线路。",
            textDesktop = "点画面进入这台设备的桌面，连接前先选一条线路。",
            need = true,
        ),
        GuideStep(
            id = "device-2",
            targetId = GuideTargetIds.PICK_GROUP,
            title = "按账号分组",
            textPhone = "这台设备绑定了哪些账号，这里就列出哪些账号的线路。",
            scene = GuideScene.PICK_ROUTE,
        ),
        GuideStep(
            id = "device-3",
            targetId = GuideTargetIds.PICK_SELECTED,
            title = "已经选好一条",
            textPhone = "默认会帮你选好一条，数字是延迟，越小越流畅。",
            scene = GuideScene.PICK_ROUTE,
        ),
        GuideStep(
            id = "device-4",
            targetId = GuideTargetIds.PICK_CONNECT,
            title = "连接",
            textPhone = "点连接后依次寻址、打洞、握手，成功就进入远控画面。",
            scene = GuideScene.PICK_ROUTE,
        ),
        GuideStep(
            id = "device-5",
            targetId = GuideTargetIds.DEVICE_TOOLS,
            title = "直接用工具",
            textPhone = "文件传输、观看模式这些可以直接点，不用先进桌面。",
        ),
        GuideStep(
            id = "device-6",
            targetId = GuideTargetIds.DEVICE_MORE,
            title = "更多",
            textPhone = "设备 ID 和它绑定的账号在这里看。",
            textDesktop = "刷新、重命名和设备详情在这里。",
        ),
    ),
    GuideScreen.ALL_DEVICES to listOf(
        GuideStep(
            id = "all-1",
            targetId = GuideTargetIds.ALL_DEVICE_ROW,
            title = "设备列表",
            textPhone = "点一行进入这台设备，行尾的图标可以看设备 ID 和绑定的账号。",
            need = true,
        ),
    ),
    GuideScreen.SERVERS to listOf(
        GuideStep(
            id = "servers-1",
            targetId = GuideTargetIds.SERVERS_DEFAULT,
            title = "默认线路",
            textPhone = "连接设备时默认走这条线路，大数字是它现在的延迟。",
            requiresSigned = true,
        ),
        GuideStep(
            id = "servers-1-empty",
            targetId = GuideTargetIds.SERVERS_DEFAULT,
            title = "默认线路",
            textPhone = "登录任意一种账号后，这里会出现可用的线路。",
            requiresSigned = false,
        ),
        GuideStep(
            id = "servers-2",
            targetId = GuideTargetIds.ROUTE_AUTO,
            title = "自动选择",
            textPhone = "选自动时，一直用延迟最低的那条线路。",
            scene = GuideScene.ROUTE,
            requiresSigned = true,
        ),
        GuideStep(
            id = "servers-3",
            targetId = GuideTargetIds.ROUTE_OFFICIAL,
            title = "官方线路",
            textPhone = "永久免费，但只负责打洞，打不通时不会中转。",
            scene = GuideScene.ROUTE,
            requiresSigned = true,
        ),
        GuideStep(
            id = "servers-4",
            targetId = GuideTargetIds.ROUTE_SERVER,
            title = "自己的服务器",
            textPhone = "自建服务器自带中继，打洞失败会自动改走中转。",
            scene = GuideScene.ROUTE,
            requiresSigned = true,
        ),
        GuideStep(
            id = "servers-5",
            targetId = GuideTargetIds.ROUTE_TS,
            title = "Tailscale",
            textPhone = "优先点对点直连，打不通时走 DERP 中转。",
            scene = GuideScene.ROUTE,
            requiresSigned = true,
        ),
        GuideStep(
            id = "servers-6",
            targetId = GuideTargetIds.SERVERS_LOGIN,
            title = "登录",
            textPhone = "三种账号可以同时登录，点一行登录或查看详情。",
        ),
        GuideStep(
            id = "servers-7",
            targetId = GuideTargetIds.SERVERS_ADD,
            title = "添加服务器",
            textPhone = "把部署时输出的地址和证书指纹粘贴进来，或者用扫一扫。",
            textDesktop = "把部署时输出的地址和证书指纹粘贴进来。",
        ),
    ),
    GuideScreen.ASSIST to listOf(
        GuideStep(
            id = "assist-1",
            targetId = GuideTargetIds.ASSIST_FIELD,
            title = "远控对方",
            textPhone = "输入对方的设备 ID 就能发起远控，对方在别的服务器上也能连。",
        ),
        GuideStep(
            id = "assist-2",
            targetId = GuideTargetIds.ASSIST_RECENT,
            title = "最近和收藏",
            textPhone = "连过的设备记在最近连接里，常用的可以收藏。",
            textDesktop = "连过的设备 ID 会留在这里，点星标收藏。",
        ),
        GuideStep(
            id = "assist-3",
            targetId = GuideTargetIds.ASSIST_HOST,
            title = "让对方远控你",
            textPhone = "把本机的设备 ID 和验证码告诉对方，对方就能连过来。",
            replacedByTailscaleOnly = true,
        ),
        GuideStep(
            id = "assist-4",
            targetId = GuideTargetIds.ASSIST_REFRESH,
            title = "验证码",
            textPhone = "验证码可以随时换一个新的。",
            replacedByTailscaleOnly = true,
        ),
        GuideStep(
            id = "assist-5",
            targetId = GuideTargetIds.ASSIST_TOGGLE,
            title = "总开关",
            textPhone = "关掉后，其他设备无法远控本机。",
            replacedByTailscaleOnly = true,
        ),
        GuideStep(
            id = "assist-6",
            targetId = GuideTargetIds.ASSIST_TS_ONLY,
            title = "本机设备 ID",
            textPhone = "只登录 Tailscale 时没有设备 ID，同一个 Tailnet 里的设备直接在「我的设备」里连。",
            tailscaleOnly = true,
        ),
    ),
    GuideScreen.ME to listOf(
        GuideStep(
            id = "me-1",
            targetId = GuideTargetIds.ME_HEAD,
            title = "当前身份",
            textPhone = "这里是你的名字和登录在哪种服务器，点开看全部账号。",
            requiresSigned = true,
        ),
        GuideStep(
            id = "me-1-empty",
            targetId = GuideTargetIds.ME_HEAD,
            title = "还没登录",
            textPhone = "点这里登录，三种账号任选。",
            requiresSigned = false,
        ),
        GuideStep(
            id = "me-2",
            targetId = GuideTargetIds.ACCOUNT_ROWS,
            title = "已登录的账号",
            textPhone = "三种账号可以同时登录，标着“显示中”的是头部现在显示的那个。",
            scene = GuideScene.ACCOUNT,
            requiresSigned = true,
        ),
        GuideStep(
            id = "me-3",
            targetId = GuideTargetIds.ACCOUNT_DISPLAY,
            title = "换一个显示",
            textPhone = "想让头部显示别的账号，在这里选。",
            scene = GuideScene.ACCOUNT,
            requiresSigned = true,
        ),
        GuideStep(
            id = "me-4",
            targetId = GuideTargetIds.ME_SCAN,
            title = "扫一扫",
            textPhone = "服务器登录码、电脑上的登录码都在这里扫，扫到后会先给你预览。",
        ),
        GuideStep(
            id = "me-5",
            targetId = GuideTargetIds.ME_GUIDE,
            title = "新手引导",
            textPhone = "想再看一遍这些提示，点这里。",
        ),
    ),
    GuideScreen.SESSION to listOf(
        GuideStep(
            id = "session-1",
            targetId = GuideTargetIds.SESSION_NET,
            title = "连接状态",
            textPhone = "信号格和已经连接的时长在这里。",
        ),
        GuideStep(
            id = "session-2",
            targetId = GuideTargetIds.SESSION_STATS,
            title = "实时数据",
            textPhone = "走哪条线路、帧率、码率和延迟都列在这里。",
            side = GuideSide.LEFT,
        ),
        GuideStep(
            id = "session-3",
            targetId = GuideTargetIds.SESSION_CC,
            title = "控制中心",
            textPhone = "线路、画质、声音和安全选项都收在这里。",
        ),
        GuideStep(
            id = "session-4",
            targetId = GuideTargetIds.CC_ROUTE,
            title = "线路",
            textPhone = "选择的线路用于下次连接；要立即切换，请先断开再重新连接。",
            scene = GuideScene.CONTROL_CENTER,
            side = GuideSide.LEFT,
        ),
        GuideStep(
            id = "session-5",
            targetId = GuideTargetIds.CC_IMAGE,
            title = "画质",
            textPhone = "预设画质、自定义码率和帧率都在这里调。",
            scene = GuideScene.CONTROL_CENTER,
            side = GuideSide.LEFT,
        ),
        GuideStep(
            id = "session-6",
            targetId = GuideTargetIds.CC_MIN,
            title = "最小化到后台",
            textPhone = "最小化后远控继续进行，设备页会显示“被控中”。",
            scene = GuideScene.CONTROL_CENTER,
            side = GuideSide.LEFT,
        ),
    ),
    GuideScreen.REMOTE to emptyList(),
    GuideScreen.FAVORITES to emptyList(),
    GuideScreen.SETTINGS to emptyList(),
)

/** 界面 → 第一次打开时依次播哪几段。手机和电脑的外壳不同。 */
fun guidePlanFor(screen: GuideScreen, isPhone: Boolean): List<GuideScreen> = when (screen) {
    GuideScreen.HOME -> if (isPhone) listOf(GuideScreen.WELCOME, GuideScreen.HOME) else listOf(GuideScreen.WELCOME)
    GuideScreen.DEVICE -> if (isPhone) listOf(GuideScreen.DEVICE) else listOf(GuideScreen.SHELL, GuideScreen.DEVICE)
    GuideScreen.ALL_DEVICES -> listOf(GuideScreen.SHELL, GuideScreen.WELCOME, GuideScreen.ALL_DEVICES)
    GuideScreen.SERVERS -> if (isPhone) listOf(GuideScreen.SERVERS) else listOf(GuideScreen.SHELL, GuideScreen.SERVERS)
    GuideScreen.ASSIST -> if (isPhone) listOf(GuideScreen.ASSIST) else listOf(GuideScreen.SHELL, GuideScreen.ASSIST)
    GuideScreen.FAVORITES, GuideScreen.SETTINGS -> listOf(GuideScreen.SHELL)
    GuideScreen.SESSION -> listOf(GuideScreen.SESSION)
    GuideScreen.REMOTE -> emptyList()
    else -> listOf(screen)
}

/** 这一段在给定登录状态下实际要讲的步骤。 */
fun guideStepsFor(
    screen: GuideScreen,
    isPhone: Boolean,
    signed: Boolean,
    tailscaleOnly: Boolean = false,
): List<GuideStep> = TOURS[screen].orEmpty().filter { step ->
    (step.requiresSigned == null || step.requiresSigned == signed) &&
        (!step.tailscaleOnly || tailscaleOnly) &&
        !(tailscaleOnly && step.replacedByTailscaleOnly)
}

/** 引导「看过」记录的持久化入口；宿主可以接自己的设置存储。 */
interface GuideSeenStore {
    fun read(): Set<String>
    fun write(keys: Set<String>)
}

class InMemoryGuideSeenStore(initial: Set<String> = emptySet()) : GuideSeenStore {
    private var keys: Set<String> = initial
    override fun read(): Set<String> = keys
    override fun write(keys: Set<String>) {
        this.keys = keys
    }
}

/** 按界面记录已读；重看时一次性清空。 */
@Stable
class GuideRegistry(
    private val store: GuideSeenStore = InMemoryGuideSeenStore(),
) {
    private var seenKeys by mutableStateOf(store.read())

    fun isSeen(screen: GuideScreen): Boolean = screen.key in seenKeys

    fun markSeen(screens: Collection<GuideScreen>) {
        if (screens.isEmpty()) return
        seenKeys = seenKeys + screens.map { it.key }
        store.write(seenKeys)
    }

    fun resetAll() {
        seenKeys = emptySet()
        store.write(seenKeys)
    }

    fun allSeen(): Set<String> = seenKeys
}

@Composable
fun rememberGuideRegistry(store: GuideSeenStore? = null): GuideRegistry {
    val resolved = store ?: remember { InMemoryGuideSeenStore() }
    return remember(resolved) { GuideRegistry(resolved) }
}

/** 应用里的「新手引导」入口：清空全部记录，由宿主回到首页后重新播。 */
fun replayGuides(registry: GuideRegistry) {
    registry.resetAll()
}
