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

data class GuideAlternative(val targetId: String, val title: String, val text: String)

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
    val alternatives: List<GuideAlternative> = emptyList(),
    val skipWhile: Set<String> = emptySet(),
) {
    fun text(isPhone: Boolean): String = if (isPhone) textPhone else textDesktop ?: textPhone

    internal fun forTarget(id: String): GuideStep = alternatives.firstOrNull { it.targetId == id }?.let {
        copy(targetId = id, title = it.title, textPhone = it.text, textDesktop = null)
    } ?: this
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
    const val PICK_LOADING = "pick.loading"
    const val PICK_EMPTY = "pick.empty"
    const val PICK_SELECTED = "pick.selected"
    const val PICK_CONNECT = "pick.connect"
    const val DEVICE_TOOLS = "device.tools"
    const val DEVICE_MORE = "device.more"
    const val DEVICE_MORE_RENAME = "device.more.rename"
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

/** 保留原型引导步骤与目标，说明当前实际可用的业务流程。 */
private val TOURS: Map<GuideScreen, List<GuideStep>> = mapOf(
    GuideScreen.WELCOME to listOf(
        GuideStep(
            id = "welcome-1",
            targetId = GuideTargetIds.WELCOME_LOGIN,
            title = "从登录开始",
            textPhone = "有三种登录方式，用一种就行，也可以都登录。",
            need = true,
            requiresSigned = false,
        ),
        GuideStep(
            id = "welcome-2",
            targetId = GuideTargetIds.LOGIN_OFFICIAL,
            title = "官方账号",
            textPhone = "公益服务提供账号、设备和连接请求；连接使用实际可用的线路，官方不提供中继。",
            scene = GuideScene.LOGIN,
        ),
        GuideStep(
            id = "welcome-3",
            targetId = GuideTargetIds.LOGIN_SERVER,
            title = "自己的服务器",
            textPhone = "使用自己部署的服务器，直连和中继以服务器公布的能力及实际线路为准。",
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
            textPhone = "帮别人或让别人帮你时来这里，选择账号来源、输入设备 ID，再由对方明确批准。",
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
            textPhone = "帮别人或让别人帮你时来这里，选择账号来源、输入设备 ID，再由对方明确批准。",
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
            textPhone = "这里按账号来源列出这台设备查到的线路。",
            scene = GuideScene.PICK_ROUTE,
            alternatives = listOf(
                GuideAlternative(GuideTargetIds.PICK_LOADING, "查询线路", "正在查询这台设备的线路，查到后会列在这里。"),
                GuideAlternative(GuideTargetIds.PICK_EMPTY, "暂无可选线路", "这里会说明当前不能选线的原因，有「重新查询」时可再查一次。"),
            ),
        ),
        GuideStep(
            id = "device-3",
            targetId = GuideTargetIds.PICK_SELECTED,
            title = "当前选中的线路",
            textPhone = "勾选的是当前线路，延迟标签会注明测的是服务器还是设备。",
            scene = GuideScene.PICK_ROUTE,
            skipWhile = setOf(GuideTargetIds.PICK_LOADING, GuideTargetIds.PICK_EMPTY),
        ),
        GuideStep(
            id = "device-4",
            targetId = GuideTargetIds.PICK_CONNECT,
            title = "连接",
            textPhone = "选好可用线路后，在这里确认并发起连接。",
            scene = GuideScene.PICK_ROUTE,
        ),
        GuideStep(
            id = "device-5",
            targetId = GuideTargetIds.DEVICE_TOOLS,
            title = "直接用工具",
            textPhone = "可以直接选择观看模式；其他工具按当前平台支持情况开放。",
        ),
        GuideStep(
            id = "device-6",
            targetId = GuideTargetIds.DEVICE_MORE,
            title = "更多",
            textPhone = "设备 ID 和它绑定的账号在这里看。",
            textDesktop = "刷新和设备详情在这里。",
            alternatives = listOf(GuideAlternative(GuideTargetIds.DEVICE_MORE_RENAME, "更多", "刷新、重命名和设备详情在这里。")),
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
            textPhone = "选择设备后，这里显示可用线路和测量值。连接前会核对目标设备和线路有效期。",
            requiresSigned = true,
        ),
        GuideStep(
            id = "servers-1-empty",
            targetId = GuideTargetIds.SERVERS_DEFAULT,
            title = "默认线路",
            textPhone = "先登录账号，再查询目标设备；只有实际可用的候选才会显示为可连接。",
            requiresSigned = false,
        ),
        GuideStep(
            id = "servers-2",
            targetId = GuideTargetIds.ROUTE_AUTO,
            title = "自动选择",
            textPhone = "自动从当前有效候选中选择线路；已建立的会话不会自动切换。",
            scene = GuideScene.ROUTE,
            requiresSigned = true,
        ),
        GuideStep(
            id = "servers-3",
            targetId = GuideTargetIds.ROUTE_OFFICIAL,
            title = "官方线路",
            textPhone = "官方提供公益账号和连接请求服务，使用实际可用的直连线路，不提供中继。",
            scene = GuideScene.ROUTE,
            requiresSigned = true,
        ),
        GuideStep(
            id = "servers-4",
            targetId = GuideTargetIds.ROUTE_SERVER,
            title = "自己的服务器",
            textPhone = "直连和中继取决于自建服务器公布的能力，以当前查询到的线路为准。",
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
            textPhone = "选择账号来源并输入对方设备 ID；对方使用其他服务器时，先添加该服务器并登录。",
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
            textPhone = "把本机的设备 ID 和账号来源告诉对方，收到请求后核对对方身份并批准。",
            requiresSigned = true,
            replacedByTailscaleOnly = true,
        ),
        GuideStep(
            id = "assist-4",
            targetId = GuideTargetIds.ASSIST_REFRESH,
            title = "连接批准",
            textPhone = "每次连接都需要明确批准，可在待处理请求中核对并拒绝陌生请求。",
            requiresSigned = true,
            replacedByTailscaleOnly = true,
        ),
        GuideStep(
            id = "assist-5",
            targetId = GuideTargetIds.ASSIST_TOGGLE,
            title = "总开关",
            textPhone = "关掉后停止接收新的远控请求；已有会话需要单独停止。",
            requiresSigned = true,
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
            textPhone = "扫描服务器登录码后，先预览服务器名称和地址，确认后再核对证书指纹。",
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
            textPhone = "这里显示实际线路与已采集的统计，尚未采集的帧率、码率或延迟会标为待采集。",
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
            textPhone = "这里展示当前平台支持的画质选项，按可用能力调整。",
            scene = GuideScene.CONTROL_CENTER,
            side = GuideSide.LEFT,
        ),
        GuideStep(
            id = "session-6",
            targetId = GuideTargetIds.CC_MIN,
            title = "最小化到后台",
            textPhone = "最小化控制窗口不会断开远控，可从任务栏恢复窗口。",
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
): List<GuideStep> = if (screen == GuideScreen.WELCOME && signed) emptyList() else TOURS[screen].orEmpty().filter { step ->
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
        val next = seenKeys + screens.map { it.key }
        if (next == seenKeys) return
        seenKeys = next
        store.write(next)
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
