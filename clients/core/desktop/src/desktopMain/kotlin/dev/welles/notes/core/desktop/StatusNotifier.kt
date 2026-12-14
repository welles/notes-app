@file:Suppress("FunctionName") // D-Bus method names are fixed by the specifications.

package dev.welles.notes.core.desktop

import java.awt.RenderingHints
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.Struct
import org.freedesktop.dbus.Tuple
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.annotations.Position
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.exceptions.DBusExecutionException
import org.freedesktop.dbus.interfaces.DBus
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.interfaces.DBusSigHandler
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.messages.DBusSignal
import org.freedesktop.dbus.types.UInt32
import org.freedesktop.dbus.types.Variant

/** One entry of the tray menu. */
class TrayMenuItem(val label: String, val onClick: () -> Unit)

/**
 * The tray icon as a StatusNotifierItem on the session bus (freedesktop/KDE spec), with its menu over
 * `com.canonical.dbusmenu`. Shown by KDE Plasma and by Cinnamon (xapp-sn-watcher), in full colour – unlike AWT's XEmbed
 * icons, which Cinnamon draws as black squares. A watcher that appears later (panel started after the app, or
 * restarted) gets the item again.
 */
class StatusNotifier(
    private val id: String,
    private val title: String,
    private val icon: BufferedImage?,
    private val items: List<TrayMenuItem>,
    private val onActivate: () -> Unit,
    /** Middle click; apart from [onActivate] so it never counts towards a double click. */
    private val onSecondaryActivate: () -> Unit = onActivate,
) : AutoCloseable {
    @Volatile
    private var connection: DBusConnection? = null

    @Volatile
    private var closed = false
    private val busName = "org.kde.StatusNotifierItem-${ProcessHandle.current().pid()}-1"

    /**
     * Connects and registers; false without a session bus. [onShown] tells whether the item is shown, i.e. taken by a
     * watcher that has a host: that may change later (see class doc), and is reported from D-Bus threads.
     */
    fun start(onShown: (Boolean) -> Unit): Boolean = runCatching {
        val conn = DBusConnectionBuilder.forSessionBus().withShared(false).build()
        connection = conn
        if (closed) return@runCatching false.also { close() }
        conn.requestBusName(busName)
        conn.exportObject(ITEM_PATH, Item())
        conn.exportObject(MENU_PATH, Menu())
        conn.addSigHandler(DBus.NameOwnerChanged::class.java, DBusSigHandler { signal ->
            if (signal.name == WATCHER) if (signal.newOwner.isNotEmpty()) register(onShown) else onShown(false)
        })
        conn.addSigHandler(Watcher.StatusNotifierHostRegistered::class.java, DBusSigHandler { register(onShown) })
        register(onShown)
        true
    }.getOrElse {
        System.err.println("StatusNotifierItem unavailable: $it")
        close()
        false
    }

    private fun register(onShown: (Boolean) -> Unit) {
        val conn = connection ?: return
        runCatching {
            conn.getRemoteObject(WATCHER, WATCHER_PATH, Watcher::class.java).RegisterStatusNotifierItem(busName)
            val host = conn.getRemoteObject(WATCHER, WATCHER_PATH, Properties::class.java)
                .Get<Boolean>(WATCHER, "IsStatusNotifierHostRegistered")
            onShown(host)
        }.onFailure { onShown(false) }
    }

    override fun close() {
        closed = true
        runCatching { connection?.disconnect() }
        connection = null
    }

    private inner class Item : StatusNotifierItem, Properties {
        override fun getObjectPath() = ITEM_PATH
        override fun Activate(x: Int, y: Int) = onActivate()
        override fun SecondaryActivate(x: Int, y: Int) = onSecondaryActivate()
        override fun ContextMenu(x: Int, y: Int) {}
        override fun Scroll(delta: Int, orientation: String) {}

        override fun <A : Any?> Get(interfaceName: String, propertyName: String): A = property(GetAll(interfaceName), propertyName)
        override fun <A : Any?> Set(interfaceName: String, propertyName: String, value: A) {}
        override fun GetAll(interfaceName: String): Map<String, Variant<*>> = mapOf(
            "WindowId" to Variant(0),
            "IconThemePath" to Variant(""),
            "OverlayIconName" to Variant(""),
            "OverlayIconPixmap" to Variant(emptyList<Pixmap>(), "a(iiay)"),
            "AttentionIconName" to Variant(""),
            "AttentionIconPixmap" to Variant(emptyList<Pixmap>(), "a(iiay)"),
            "AttentionMovieName" to Variant(""),
            "Category" to Variant("ApplicationStatus"),
            "Id" to Variant(id),
            "Title" to Variant(title),
            "Status" to Variant("Active"),
            "IconName" to Variant(""),
            "IconPixmap" to Variant(pixmaps, "a(iiay)"),
            "ToolTip" to Variant(ToolTip("", pixmaps, title, ""), "(sa(iiay)ss)"),
            "ItemIsMenu" to Variant(false),
            "Menu" to Variant(DBusPath(MENU_PATH)),
        )
    }

    private val pixmaps: List<Pixmap> by lazy { icon?.let { img -> PIXMAP_SIZES.map { Pixmap.of(img, it) } } ?: emptyList() }

    private inner class Menu : DBusMenu, Properties {
        override fun getObjectPath() = MENU_PATH

        private fun props(itemId: Int): Map<String, Variant<*>> =
            if (itemId == 0) mapOf("children-display" to Variant("submenu"))
            else mapOf("label" to Variant(items[itemId - 1].label), "enabled" to Variant(true), "visible" to Variant(true))

        private fun layout(itemId: Int, depth: Int): MenuLayout {
            val children = if (itemId == 0 && depth != 0) items.indices.map { Variant(layout(it + 1, depth - 1), LAYOUT_SIGNATURE) } else emptyList()
            return MenuLayout(itemId, props(itemId), children)
        }

        override fun GetLayout(parentId: Int, recursionDepth: Int, propertyNames: List<String>) =
            LayoutReply<UInt32, MenuLayout>(UInt32(1), layout(parentId.coerceIn(0, items.size), recursionDepth))

        override fun GetGroupProperties(ids: List<Int>, propertyNames: List<String>): List<ItemProperties> =
            ids.ifEmpty { (0..items.size).toList() }.filter { it in 0..items.size }.map { ItemProperties(it, props(it)) }

        override fun GetProperty(id: Int, name: String): Variant<*> = props(id)[name] ?: Variant("")

        override fun Event(id: Int, eventId: String, data: Variant<*>, timestamp: UInt32) {
            if (eventId == "clicked") items.getOrNull(id - 1)?.onClick?.invoke()
        }

        override fun EventGroup(events: List<MenuEvent>): List<Int> {
            events.forEach { Event(it.id, it.eventId, it.data, it.timestamp) }
            return emptyList()
        }

        override fun AboutToShow(id: Int) = false
        override fun AboutToShowGroup(ids: List<Int>) = AboutToShowReply<List<Int>, List<Int>>(emptyList(), emptyList())

        override fun <A : Any?> Get(interfaceName: String, propertyName: String): A = property(GetAll(interfaceName), propertyName)
        override fun <A : Any?> Set(interfaceName: String, propertyName: String, value: A) {}
        override fun GetAll(interfaceName: String): Map<String, Variant<*>> = mapOf(
            "Version" to Variant(UInt32(3)),
            "TextDirection" to Variant("ltr"),
            "Status" to Variant("normal"),
            "IconThemePath" to Variant(emptyList<String>(), "as"),
        )
    }

    companion object {
        private const val ITEM_PATH = "/StatusNotifierItem"
        private const val MENU_PATH = "/MenuBar"
        private const val WATCHER = "org.kde.StatusNotifierWatcher"
        private const val WATCHER_PATH = "/StatusNotifierWatcher"
        private const val LAYOUT_SIGNATURE = "(ia{sv}av)"
        private val PIXMAP_SIZES = listOf(16, 22, 24, 32, 48, 64)

        /** The app's icon ([DesktopAppSpec.iconResource]) as an image. */
        fun iconImage(spec: DesktopAppSpec): BufferedImage? =
            runCatching { DesktopAppSpec::class.java.getResourceAsStream(spec.iconResource)?.use { ImageIO.read(it) } }.getOrNull()
    }
}

@Suppress("UNCHECKED_CAST")
private fun <A> property(all: Map<String, Variant<*>>, name: String): A =
    (all[name] ?: throw DBusExecutionException("Unknown property $name")) as A

/** Icon in StatusNotifierItem form: ARGB32, network byte order. */
@JvmSuppressWildcards
class Pixmap(
    @field:Position(0) val width: Int,
    @field:Position(1) val height: Int,
    @field:Position(2) val data: ByteArray,
) : Struct() {
    companion object {
        fun of(source: BufferedImage, size: Int): Pixmap {
            val img = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
            img.createGraphics().apply {
                setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
                setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
                drawImage(source, 0, 0, size, size, null)
                dispose()
            }
            val bytes = ByteArray(size * size * 4)
            var i = 0
            for (y in 0 until size) for (x in 0 until size) {
                val argb = img.getRGB(x, y)
                bytes[i++] = (argb ushr 24).toByte()
                bytes[i++] = (argb ushr 16).toByte()
                bytes[i++] = (argb ushr 8).toByte()
                bytes[i++] = argb.toByte()
            }
            return Pixmap(size, size, bytes)
        }
    }
}

@JvmSuppressWildcards
class ToolTip(
    @field:Position(0) val iconName: String,
    @field:Position(1) val icon: List<Pixmap>,
    @field:Position(2) val title: String,
    @field:Position(3) val text: String,
) : Struct()

@JvmSuppressWildcards
class MenuLayout(
    @field:Position(0) val id: Int,
    @field:Position(1) val properties: Map<String, Variant<*>>,
    @field:Position(2) val children: List<Variant<*>>,
) : Struct()

@JvmSuppressWildcards
class ItemProperties(
    @field:Position(0) val id: Int,
    @field:Position(1) val properties: Map<String, Variant<*>>,
) : Struct()

@JvmSuppressWildcards
class MenuEvent(
    @field:Position(0) val id: Int,
    @field:Position(1) val eventId: String,
    @field:Position(2) val data: Variant<*>,
    @field:Position(3) val timestamp: UInt32,
) : Struct()

/** dbus-java takes a tuple's member types from its type arguments, so tuples are generic. */
class LayoutReply<A, B>(@field:Position(0) val revision: A, @field:Position(1) val layout: B) : Tuple()

class AboutToShowReply<A, B>(@field:Position(0) val updatesNeeded: A, @field:Position(1) val idErrors: B) : Tuple()

@DBusInterfaceName("org.kde.StatusNotifierItem")
interface StatusNotifierItem : DBusInterface {
    fun Activate(x: Int, y: Int)
    fun SecondaryActivate(x: Int, y: Int)
    fun ContextMenu(x: Int, y: Int)
    fun Scroll(delta: Int, orientation: String)
}

@DBusInterfaceName("org.kde.StatusNotifierWatcher")
interface Watcher : DBusInterface {
    fun RegisterStatusNotifierItem(service: String)

    class StatusNotifierHostRegistered(path: String) : DBusSignal(path)
}

@JvmSuppressWildcards
@DBusInterfaceName("com.canonical.dbusmenu")
interface DBusMenu : DBusInterface {
    fun GetLayout(parentId: Int, recursionDepth: Int, propertyNames: List<String>): LayoutReply<UInt32, MenuLayout>
    fun GetGroupProperties(ids: List<Int>, propertyNames: List<String>): List<ItemProperties>
    fun GetProperty(id: Int, name: String): Variant<*>
    fun Event(id: Int, eventId: String, data: Variant<*>, timestamp: UInt32)
    fun EventGroup(events: List<MenuEvent>): List<Int>
    fun AboutToShow(id: Int): Boolean
    fun AboutToShowGroup(ids: List<Int>): AboutToShowReply<List<Int>, List<Int>>
}
