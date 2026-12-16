package mc189.loader;

import net.minecraft.launchwrapper.Launch;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.*;

/**
 * Высокий мир (сервер ±100000): клиент держит окно 2048 блоков (128 секций, TallTransformer),
 * отрисовка по вертикали — кольцо как по горизонтали (TallView).
 *
 * Протокол (сообщения MC189|*, числа big-endian):
 *   S→C Hello; C→S Hi(версия 3: 2 — высокий мир, 3 — ещё и планеты v3, MC189|Planet)
 *   S→C Win(wy, высота)            окно заменено целиком (телепорт): столбцы придут заново
 *   S→C Shift(k, wy); C→S Ack(wy)  окно сдвинуто на k секций, клиент переносит всё у себя
 *   S→C Col(cx, cz, n, n×(idx u8, 4096×u16 LE))  столбец целиком (остальные секции — пусто)
 *   S→C Sec(...так же...)                        только перечисленные секции
 *   S→C Unl(cx, cz)                              выгрузить столбец
 * Мировой Y = клиентский + wy. Имена 1.8.9 — по таблицам MCP, проверяются в --mc189-verify.
 */
public final class Tall {
    public static final int VERSION = 3;
    /** низ окна (мировой Y = клиентский + wy) */
    static volatile int wy;

    /** Мировой Y по клиентскому (окно высокого мира): для температуры биома (TallTransformer.patchBiomeTemp). */
    public static int worldY(int clientY) {
        return clientY + wy;
    }
    static boolean ready;
    static long lastShiftUs, shifts;
    /** растёт на каждом Win: устаревшие столбцы из очереди не применять */
    static int epoch;

    static Class<?> cMc, cWorld, cWorldClient, cChunkProv, cChunk, cSec, cNibble, cEntity, cLiving, cOtherMP, cPlayerSP,
            cMulti, cBox, cPos, cTE, cRG, cVF, cRC, cCompiled, cS3F, cC17, cPB, cHandler, cEffects, cCtrl, cPacket, cFacing;
    /** id биома «джунгли» в 1.8.9 */
    static final byte JUNGLE = 21;
    static java.lang.reflect.Method mBiomes;
    static Field fMcInst, fMcWorld, fMcPlayer, fMcRG, fMcEffects, fMcCtrl, fMcView, fWcProv, fProvList, fProvBlank, fWorldEntities,
            fChStorage, fChEntities, fChTE, fChPrecip, fChHeight, fChHeightMin, fChTerrain, fChLight, fSecY, fSecSky, fNibData,
            fPosY, fPrevY, fLastY, fServerY, fChunkY, fLivingNewY, fOtherY, fSpReportedY,
            fTePos, fRgVF, fRgDirty, fRgInfos, fVfY, fVfX, fVfZ, fVfArr, fRcCompiled, fRcTask, fTaskStatus, fDummy, fS3FChannel, fS3FData;
    static Method mSecEmpty, mHeight, mSecData, mSecRecount, mBox, mSetBox, mBoxOffset, mPosAdd, mPosX, mPosY, mPosZ, mPosOffset,
            mRcPos, mRcSetPos, mRcNeedsUpdate, mRcIsNeedsUpdate, mRgMark, mClearFx, mResetBreak, mSend, mProvide, mPreChunk;
    static Constructor<?> kSec, kMulti, kPos, kC17, kPB;
    static Method mUnpooledBuffer, mBufWriteInt, mBufReadable, mBufReadBytes;
    // только у OptiFine (может не быть)
    static Method mResetClouds, mVboRegion;

    /** Находит все поля/методы. Возвращает список того, чего нет (пустой — всё на месте). */
    static List<String> resolve(ClassLoader cl) {
        List<String> miss = new ArrayList<String>();
        try {
            cMc = cls(cl, "ave", miss); cWorld = cls(cl, "adm", miss); cWorldClient = cls(cl, "bdb", miss);
            cChunkProv = cls(cl, "bcz", miss); cChunk = cls(cl, "amy", miss); cSec = cls(cl, "amz", miss);
            cNibble = cls(cl, "amw", miss); cEntity = cls(cl, "pk", miss); cLiving = cls(cl, "pr", miss);
            cOtherMP = cls(cl, "bex", miss); cPlayerSP = cls(cl, "bew", miss); cMulti = cls(cl, "ne", miss);
            cBox = cls(cl, "aug", miss); cPos = cls(cl, "cj", miss); cTE = cls(cl, "akw", miss);
            cRG = cls(cl, "bfr", miss); cVF = cls(cl, "bga", miss); cRC = cls(cl, "bht", miss);
            cCompiled = cls(cl, "bhq", miss); cS3F = cls(cl, "gg", miss); cC17 = cls(cl, "im", miss);
            cPB = cls(cl, "em", miss); cHandler = cls(cl, "bcy", miss); cEffects = cls(cl, "bec", miss);
            cCtrl = cls(cl, "bda", miss); cPacket = cls(cl, "ff", miss); cFacing = cls(cl, "cq", miss);
            if (!miss.isEmpty()) return miss;

            fMcInst = fld(cMc, "S", miss); fMcWorld = fld(cMc, "f", miss); fMcPlayer = fld(cMc, "h", miss);
            fMcRG = fld(cMc, "g", miss); fMcEffects = fld(cMc, "j", miss); fMcCtrl = fld(cMc, "c", miss); fMcView = fld(cMc, "ad", miss);
            fWcProv = fld(cWorldClient, "b", miss); fProvList = fld(cChunkProv, "d", miss); fProvBlank = fld(cChunkProv, "b", miss);
            fWorldEntities = fld(cWorld, "f", miss);
            fChStorage = fld(cChunk, "d", miss); fChEntities = fld(cChunk, "m", miss); fChTE = fld(cChunk, "l", miss);
            fChPrecip = fld(cChunk, "f", miss); fChHeight = fld(cChunk, "j", miss); fChHeightMin = fld(cChunk, "t", miss);
            fChTerrain = fld(cChunk, "n", miss); fChLight = fld(cChunk, "o", miss);
            fSecY = fld(cSec, "a", miss); fSecSky = fld(cSec, "f", miss); fNibData = fld(cNibble, "a", miss);
            fPosY = fld(cEntity, "t", miss); fPrevY = fld(cEntity, "q", miss); fLastY = fld(cEntity, "Q", miss);
            fServerY = fld(cEntity, "bX", miss); fChunkY = fld(cEntity, "af", miss);
            fLivingNewY = fld(cLiving, "be", miss); fOtherY = fld(cOtherMP, "d", miss); fSpReportedY = fld(cPlayerSP, "bL", miss);
            fTePos = fld(cTE, "c", miss);
            fRgVF = fld(cRG, "o", miss); fRgDirty = fld(cRG, "ac", miss); fRgInfos = fld(cRG, "m", miss);
            fVfY = fld(cVF, "c", miss); fVfX = fld(cVF, "d", miss); fVfZ = fld(cVF, "e", miss); fVfArr = fld(cVF, "f", miss);
            fRcCompiled = fld(cRC, "b", miss); fRcTask = fld(cRC, "i", miss); fDummy = fld(cCompiled, "a", miss);
            // ChunkCompileTaskGenerator.status: у построенного куска задача остаётся в поле i со статусом DONE
            fTaskStatus = fld(cls(cl, "bhn", miss), "g", miss);
            fS3FChannel = fld(cS3F, "a", miss); fS3FData = fld(cS3F, "b", miss);

            mHeight = mth(cChunk, "a", miss); mBiomes = mth(cChunk, "k", miss); mSecData = mth(cSec, "g", miss); mSecRecount = mth(cSec, "e", miss);
            mSecEmpty = mth(cSec, "a", miss);
            mBox = mth(cEntity, "aR", miss); mSetBox = mth(cEntity, "a", miss, cBox);
            mBoxOffset = mth(cBox, "c", miss, double.class, double.class, double.class);
            mPosAdd = mth(cPos, "a", miss, int.class, int.class, int.class);
            mPosX = mth(cPos, "n", miss); mPosY = mth(cPos, "o", miss); mPosZ = mth(cPos, "p", miss);
            mPosOffset = mth(cPos, "a", miss, cFacing, int.class);
            mRcPos = mth(cRC, "j", miss); mRcSetPos = mth(cRC, "a", miss, cPos);
            mRcNeedsUpdate = mth(cRC, "a", miss, boolean.class); mRcIsNeedsUpdate = mth(cRC, "l", miss);
            mRgMark = mth(cRG, "a", miss, int.class, int.class, int.class, int.class, int.class, int.class);
            mClearFx = mth(cEffects, "a", miss, cWorld); mResetBreak = mth(cCtrl, "c", miss);
            mSend = mth(cHandler, "a", miss, cPacket); mProvide = mth(cChunkProv, "d", miss, int.class, int.class);
            mPreChunk = mth(cWorldClient, "b", miss, int.class, int.class, boolean.class);

            kSec = ctor(cSec, miss, int.class, boolean.class); kMulti = ctor(cMulti, miss, Class.class);
            kPos = ctor(cPos, miss, int.class, int.class, int.class); kC17 = ctor(cC17, miss, String.class, cPB);
            Class<?> byteBuf = Class.forName("io.netty.buffer.ByteBuf", false, cl);
            kPB = ctor(cPB, miss, byteBuf);
            Class<?> up = Class.forName("io.netty.buffer.Unpooled", true, cl);
            mUnpooledBuffer = up.getMethod("buffer");
            mBufWriteInt = byteBuf.getMethod("writeInt", int.class);
            mBufReadable = byteBuf.getMethod("readableBytes");
            mBufReadBytes = byteBuf.getMethod("readBytes", byte[].class);
            mResetClouds = optional(cRG, "resetClouds");
            mVboRegion = optional(cVF, "updateVboRegion", cRC);
        } catch (Throwable t) {
            miss.add("ошибка: " + t);
        }
        ready = miss.isEmpty();
        return miss;
    }

    static Class<?> cls(ClassLoader cl, String n, List<String> miss) {
        try {
            return Class.forName(n, false, cl);
        } catch (Throwable t) {
            miss.add("класс " + n);
            return null;
        }
    }

    static Field fld(Class<?> c, String n, List<String> miss) {
        try {
            Field f = c.getDeclaredField(n);
            f.setAccessible(true);
            return f;
        } catch (Throwable t) {
            miss.add("поле " + c.getName() + "." + n);
            return null;
        }
    }

    static Method mth(Class<?> c, String n, List<String> miss, Class<?>... args) {
        try {
            Method m;
            try {
                m = c.getDeclaredMethod(n, args);
            } catch (NoSuchMethodException e) {
                m = c.getMethod(n, args); // объявлен в родителе (BlockPos → Vec3i)
            }
            m.setAccessible(true);
            return m;
        } catch (Throwable t) {
            miss.add("метод " + c.getName() + "." + n + Arrays.toString(args));
            return null;
        }
    }

    static Method optional(Class<?> c, String n, Class<?>... args) {
        try {
            Method m = c.getDeclaredMethod(n, args);
            m.setAccessible(true);
            return m;
        } catch (Throwable t) {
            return null;
        }
    }

    static Constructor<?> ctor(Class<?> c, List<String> miss, Class<?>... args) {
        try {
            Constructor<?> k = c.getDeclaredConstructor(args);
            k.setAccessible(true);
            return k;
        } catch (Throwable t) {
            miss.add("конструктор " + c.getName() + Arrays.toString(args));
            return null;
        }
    }

    /** Строка для оверлея F7. */
    static String status() {
        if (!ready || shifts == 0 && wy == 0) return null;
        int infos = -1;
        try {
            infos = ((List<?>) fRgInfos.get(fMcRG.get(fMcInst.get(null)))).size();
        } catch (Throwable ignored) {}
        String sky = SkyLight.status();
        return "TALL WY " + wy + "  SHIFTS " + shifts + "  LAST " + lastShiftUs / 1000 + "MS  QUEUE " + queue.size() + "  VISIBLE " + infos
                + (sky == null ? "" : "  " + sky);
    }

    /** При старте игры: найти всё заранее. */
    static void init() {
        List<String> miss = resolve(Launch.classLoader);
        System.out.println(miss.isEmpty() ? "[tall] высокий мир готов (клиент " + TallView.H + " блоков)" : "[tall] высокий мир выключен, нет: " + miss);
    }

    // ---------- вшито в начало NetHandlerPlayClient.handleCustomPayload (после переключения на главный поток) ----------

    /** true — сообщение наше, игре его не отдавать. */
    public static boolean onPayload(Object handler, Object packet) {
        if (!ready || !cS3F.isInstance(packet)) return false; // имена не сошлись — ведём себя как обычная игра
        try {
            String ch = (String) fS3FChannel.get(packet);
            if (ch == null || !ch.startsWith("MC189|")) return false;
            Object buf = fS3FData.get(packet);
            byte[] d = new byte[(Integer) mBufReadable.invoke(buf)];
            mBufReadBytes.invoke(buf, (Object) d);
            if (ch.equals("MC189|Hello")) {
                boolean same = Transfer.onHello(); // переход между серверами без переподключения
                Join.hello();
                queue.clear(); // столбцы и окно прошлого мира
                lightQueue.clear();
                epoch++;
                TallView.clearRanges();
                if (same) Class.forName("Mc189Transfer", true, Items.cl()).getMethod("clearPlayers", Object.class).invoke(null, handler);
                HoBuild.reset();
                // Hi — до пароля (docs/FAST-START.md Б1): новый сервер видит «высокий клиент» уже при проверке пароля и
                // сразу строит наш вид — без 1,5 МБ ванильных столбцов перед первым 0x08. Старый сервер кладёт Hi в
                // очередь ранних пакетов и обрабатывает после входа — как раньше. Пароль по-прежнему обязателен до мира.
                sendHi(handler);
                sendBytes(handler, "MC189|Auth", Auth.answer(d));
                Join.sent();
                sendBytes(handler, "MC189|HoHello", new byte[] {1});
                Dual.hello(handler); // умеем ли режимы на 1.21.11 (docs/DUAL.md)
                Ships.reset(); // новое подключение — кораблей прошлого мира нет
                Planet.reset();
                Zone.reset();
                SkyLight.reset(); // флаг света неба шлёт сервер в MC189|World (docs/SAO-MODE.md §5)
                session = new java.lang.ref.WeakReference<Object>(handler); // наш сервер: соединение (checkSession)
                BuilderSelection.clear();
                byte[] skin = Skins.mine();
                if (skin != null) sendBytes(handler, "MC189|Skin", skin);
                Items.hello(handler); // свои предметы: хэш пакета из кэша (docs/ITEMS-V1.md §7)
                ClientMods.hello(handler); // модули с сервера (docs/CLIENT-MODULES.md)
                Canvas.hello(handler); // меню-холсты (docs/GPT-MENU.md)
                Guns.hello(handler); // оружие TACZ: клиент с поддержкой (docs/TACZ-CLIENT.md)
                Offhand.reset(handler);
                NpcModels.reset(); // модели НПС: привязки прошлого подключения (docs/LOBBY.md §7)
                Holo.reset(); // голограммы-панели прошлого подключения (docs/HOLO.md)
                SignHooks.reset(); // тексты табличек 26.3
                Assets.reset();
                Scale.reset(); // рост игроков прошлого сервера
                Paint.reset();
                Arena.reset();
                Pose.reset();
                Notices.reset();
                Hands.reset(); // положение предметов прошлого сервера
            } else if (ClientMods.taken(ch)) {
                ClientMods.onPayload(ch, d); // канал забрал модуль с сервера
            } else if (ch.equals("MC189|Holo")) {
                Holo.onPayload(d);
            } else if (ch.equals("MC189|Asset")) {
                Assets.onPayload(d);
            } else if (ch.equals("MC189|HoloEd")) {
                HoloEditor.onPayload(d);
            } else if (ch.equals("MC189|NpcEd")) {
                NpcEditor.onPayload(d); // редактор НПС (docs/LOBBY.md §5)
            } else if (ch.equals("MC189|Pose")) {
                Pose.onPayload(d); // позы «Хамелеона»
            } else if (ch.equals("MC189|Arena")) {
                Arena.onPayload(d); // правила мини-игры «Хамелеон»
            } else if (ch.equals("MC189|Toast")) {
                Notices.onPayload(d); // оповещение справа сверху
            } else if (ch.equals("MC189|Round")) {
                Notices.onRound(d); // панель раунда «Хамелеона»
            } else if (ch.equals("MC189|Scale")) {
                Scale.onPayload(d); // рост игроков («Хамелеон»)
            } else if (ch.equals("MC189|Paint")) {
                Paint.onPayload(handler, d); // окно раскраски («Хамелеон», docs/CHAMELEON-MODE.md §2)
            } else if (ch.equals("MC189|Dual")) {
                Dual.onPayload(handler, d); // режим на 1.21.11 в том же окне (docs/DUAL.md)
            } else if (ch.equals("MC189|Transfer")) {
                Transfer.onPayload(handler, d); // переход в другой режим через прокси (docs/BRIDGE.md)
            } else if (ch.equals("MC189|Hands")) {
                Hands.onPayload(d); // положение предметов в руке
            } else if (ch.equals("MC189|HandEd")) {
                HandEditor.open();
            } else if (ch.equals("MC189|SwitchNo")) {
                Transfer.onNo();
            } else if (ch.equals("MC189|TpSoon")) {
                Fade.soon();
            } else if (ch.equals("MC189|Tp")) {
                teleport(i32(d, 0), i32(d, 4));
            } else if (ch.equals("MC189|Modes")) {
                ModeSelect.onPayload(d); // меню выбора режима (docs/MODES-MENU.md)
            } else if (ch.equals("MC189|Model")) {
                NpcModels.onPayload(handler, d);
            } else if (ch.equals("MC189|HoBuild")) {
                HoBuild.onPayload(d);
            } else if (ch.equals("MC189|Ship")) {
                Ships.onPayload(d);
            } else if (ch.equals("MC189|Items") || ch.equals("MC189|ItemsP")) {
                Items.onPayload(ch, d);
            } else if (ch.equals("MC189|GunFx")) {
                Guns.onFx(d);
            } else if (ch.equals("MC189|OffHand")) {
                Offhand.onPayload(d);
            } else if (ch.equals("MC189|OffP")) {
                Offhand.onOther(d);
            } else if (ch.equals("MC189|Ui")) {
                Screens.onPayload(d);
            } else if (ch.equals("MC189|Canvas")) {
                Canvas.onPayload(d);
            } else if (ch.equals("MC189|EditSel")) {
                BuilderSelection.onPayload(d);
            } else if (ch.equals("MC189|Skin")) {
                Skins.onSkin(d);
            } else if (ch.equals("MC189|Win")) {
                Join.win();
                int nw = i32(d, 0);
                boolean cull = d.length >= 8 && i32(d, 4) == TallView.H; // отсечение пустого — только в высоком режиме
                // то же окно — очередь и высоты столбцов верны: не выбрасывать (иначе дыры, которые сервер не дошлёт)
                if (nw != wy || cull != TallView.cull) {
                    wy = nw;
                    epoch++; // столбцы старого окна в очереди больше не нужны
                    SkyLight.clearQueue();
                    TallView.clearRanges();
                }
                TallView.cull = cull;
            } else if (ch.equals("MC189|Shift")) {
                shift(i32(d, 0));
                wy = i32(d, 4);
                send(handler, "MC189|Ack", wy);
            } else if (ch.equals("MC189|Col") || ch.equals("MC189|Sec")) {
                if (ch.equals("MC189|Col")) Join.col();
                queue.add(new Pending(ch.equals("MC189|Col") ? Pending.COL : Pending.SEC, d, wy >> 4, epoch));
            } else if (ch.equals("MC189|Planet")) {
                Planet.onPayload(d); // планеты v3: ENV, переход, карты (docs/PLANETS-V3.md E.4)
            } else if (ch.equals("MC189|Bodies")) {
                Space.onBodies(d);
            } else if (ch.equals("MC189|Rocks")) {
                Space.onRocks(d);
            } else if (ch.equals("MC189|World")) {
                Join.world(i32(d, 0));
                Space.active = i32(d, 0) == 1;
                if (!Space.active) Space.clearRocks();
                Planet.onWorld(i32(d, 0));
                Zone.onWorld(i32(d, 0));
                SkyLight.onWorld(d); // второе поле (необязательное): флаги, бит 0 — настоящий свет неба (режим sao)
                Holo.reset(); // голограммы прошлого мира; сервер покажет нужные заново
                SignHooks.reset();
                Drill.beams.clear(); // лучи прошлого мира; горящие в космосе сервер пришлёт заново (BEAM при входе)
            } else if (ch.equals("MC189|Zone")) {
                Zone.onPayload(d); // заражённые зоны башен ИИ (docs/TOWERS-DRILL-5G.md §6)
            } else if (ch.equals("MC189|Unl")) {
                queue.add(new Pending(Pending.UNL, d, 0, epoch));
            } else {
                ClientMods.onPayload(ch, d); // список модулей или сообщение одному из них
            }
        } catch (Throwable t) {
            System.err.println("[tall] ошибка сообщения: " + t);
            t.printStackTrace();
        }
        return true;
    }

    /** Соединение (NetHandlerPlayClient), по которому пришёл MC189|Hello; null — не наш сервер или уже вышли. */
    static volatile java.lang.ref.WeakReference<Object> session;
    static Field fPlayerConn;
    static boolean connFailed;

    /**
     * Каждый тик игрока и кадр неба: соединение игрока не то, что было с нашим сервером (вышел из сети, другой сервер,
     * одиночная игра) — состояние нашего сервера сбросить: окружение и переход планеты, космос, корабли. Иначе небо,
     * туман, облака и строка HUD планеты (и белый экран перехода) остаются в чужом мире.
     */
    static void checkSession() {
        if (session == null || connFailed) return;
        try {
            Object player = fMcPlayer.get(fMcInst.get(null)); // только свой игрок (у чужих соединения нет)
            if (player == null) return;
            onConn(conn(player));
        } catch (Throwable t) {
            connFailed = true;
        }
    }

    /** Соединение игрока (поле типа NetHandlerPlayClient у EntityPlayerSP); null — не найдено. */
    static Object conn(Object player) throws Exception {
        if (fPlayerConn == null) {
            if (connFailed || cHandler == null) return null;
            for (Class<?> c = player.getClass(); c != null && fPlayerConn == null; c = c.getSuperclass())
                for (Field f : c.getDeclaredFields())
                    if (f.getType() == cHandler && !java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                        f.setAccessible(true);
                        fPlayerConn = f;
                        break;
                    }
            if (fPlayerConn == null) {
                connFailed = true;
                System.err.println("[tall] соединение игрока не найдено: состояние сервера при выходе не сбрасывается");
                return null;
            }
        }
        return fPlayerConn.get(player);
    }

    /** Сейчас соединение conn: не наше — сбросить состояние нашего сервера (один раз). null — неизвестно, не трогаем. */
    static void onConn(Object conn) {
        java.lang.ref.WeakReference<Object> s = session;
        if (s == null || conn == null || conn == s.get()) return;
        session = null;
        Planet.reset();
        Space.active = false;
        Space.clearRocks();
        Ships.reset();
        SkyLight.reset();
    }

    static int i32(byte[] d, int at) {
        return (d[at] & 0xFF) << 24 | (d[at + 1] & 0xFF) << 16 | (d[at + 2] & 0xFF) << 8 | (d[at + 3] & 0xFF);
    }

    static String build;

    /** Метка выпуска этого загрузчика (mc189_build.txt, кладёт build-loader): «коммит-время»; нет — пусто. */
    static String build() {
        if (build != null) return build;
        String s = "";
        try {
            java.io.InputStream in = Tall.class.getResourceAsStream("/mc189_build.txt");
            if (in != null) {
                java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
                byte[] t = new byte[256];
                for (int n; (n = in.read(t)) > 0; ) o.write(t, 0, n);
                in.close();
                s = new String(o.toByteArray(), Nav.UTF8).trim();
            }
        } catch (Throwable ignored) {
        }
        return build = s;
    }

    /** Hi: версия протокола и дальность по вертикали из лаунчера (0 — как по горизонтали). */
    static void sendHi(Object handler) throws Exception {
        Object buf = mUnpooledBuffer.invoke(null);
        mBufWriteInt.invoke(buf, VERSION);
        mBufWriteInt.invoke(buf, TallView.VRD);
        // метка выпуска загрузчика (docs/CLIENT-UPDATES.md): сервер скажет «перезапусти лаунчер», если вышел новее
        byte[] b = build().getBytes(Nav.UTF8);
        if (b.length > 0 && b.length <= 64) {
            mBufWriteInt.invoke(buf, b.length);
            buf.getClass().getMethod("writeBytes", byte[].class).invoke(buf, (Object) b);
        }
        mSend.invoke(handler, kC17.newInstance("MC189|Hi", kPB.newInstance(buf)));
    }

    static void sendBytes(Object handler, String channel, byte[] data) throws Exception {
        Object buf = mUnpooledBuffer.invoke(null);
        buf.getClass().getMethod("writeBytes", byte[].class).invoke(buf, (Object) data);
        mSend.invoke(handler, kC17.newInstance(channel, kPB.newInstance(buf)));
    }

    static void send(Object handler, String channel, Integer value) throws Exception {
        Object buf = mUnpooledBuffer.invoke(null);
        if (value != null) mBufWriteInt.invoke(buf, value);
        mSend.invoke(handler, kC17.newInstance(channel, kPB.newInstance(buf)));
    }

    // ---------- сдвиг окна ----------

    /** Всё у клиента опускается на 16·k блоков (k>0 — окно уехало вверх). */
    static void shift(int k) throws Throwable {
        long t0 = System.nanoTime();
        int dy = -16 * k;
        Object mc = fMcInst.get(null);
        Object world = fMcWorld.get(mc);
        if (world == null || k == 0) return;
        lightQueue.clear(); // координаты окна сдвигаются; столбцы придут заново со своими лампами
        SkyLight.clearQueue();

        // 1. существа (позиции, рамки, цели плавного движения)
        List<?> entities = new ArrayList<Object>((List<?>) fWorldEntities.get(world));
        for (Object e : entities) {
            fPosY.setDouble(e, fPosY.getDouble(e) + dy);
            fPrevY.setDouble(e, fPrevY.getDouble(e) + dy);
            fLastY.setDouble(e, fLastY.getDouble(e) + dy);
            fServerY.setInt(e, fServerY.getInt(e) + dy * 32);
            Object box = mBox.invoke(e);
            if (box != null) mSetBox.invoke(e, mBoxOffset.invoke(box, 0.0, (double) dy, 0.0));
            if (cLiving.isInstance(e)) fLivingNewY.setDouble(e, fLivingNewY.getDouble(e) + dy);
            if (cOtherMP.isInstance(e)) fOtherY.setDouble(e, fOtherY.getDouble(e) + dy);
            if (cPlayerSP.isInstance(e)) fSpReportedY.setDouble(e, fSpReportedY.getDouble(e) + dy);
        }

        TallView.shiftRanges(k);
        // 2. чанки: секции, списки существ, блоки с содержимым, карты высот
        Object prov = fWcProv.get(world);
        List<?> chunks = new ArrayList<Object>((List<?>) fProvList.get(prov));
        for (Object ch : chunks) {
            Object[] st = (Object[]) fChStorage.get(ch);
            Object[] old = st.clone();
            for (int i = 0; i < st.length; i++) {
                int from = i + k;
                Object s = from >= 0 && from < st.length ? old[from] : null;
                if (s != null) fSecY.setInt(s, i << 4);
                st[i] = s;
            }
            Object[] lists = (Object[]) fChEntities.get(ch);
            List<Object> inChunk = new ArrayList<Object>();
            for (int i = 0; i < lists.length; i++) {
                for (Object e : (Iterable<?>) lists[i]) inChunk.add(e);
                lists[i] = kMulti.newInstance(cEntity);
            }
            for (Object e : inChunk) {
                int idx = Math.max(0, Math.min(lists.length - 1, (int) Math.floor(fPosY.getDouble(e) / 16.0)));
                ((Collection<Object>) lists[idx]).add(e);
                fChunkY.setInt(e, idx);
            }
            Map<Object, Object> te = (Map<Object, Object>) fChTE.get(ch);
            if (!te.isEmpty()) {
                Map<Object, Object> moved = new LinkedHashMap<Object, Object>();
                for (Map.Entry<Object, Object> en : te.entrySet()) {
                    Object np = mPosAdd.invoke(en.getKey(), 0, dy, 0);
                    fTePos.set(en.getValue(), np);
                    moved.put(np, en.getValue());
                }
                te.clear();
                te.putAll(moved);
            }
            Arrays.fill((int[]) fChPrecip.get(ch), -999);
            int[] hm = (int[]) fChHeight.get(ch); // сдвинуть, а не пересчитывать (дорого)
            int min = Integer.MAX_VALUE;
            for (int i = 0; i < hm.length; i++) {
                hm[i] = Math.max(0, Math.min(TallView.H, hm[i] + dy));
                min = Math.min(min, hm[i]);
            }
            fChHeightMin.setInt(ch, min);
        }
        long t1 = System.nanoTime();

        // 3. частицы и начатое ломание — сбросить
        mClearFx.invoke(fMcEffects.get(mc), world);
        Object ctrl = fMcCtrl.get(mc);
        if (ctrl != null) mResetBreak.invoke(ctrl);

        // 4. куски отрисовки: по кольцу вместе с содержимым, без перестройки
        Object rg = fMcRG.get(mc);
        Object vf = rg == null ? null : fRgVF.get(rg);
        boolean regions = optifineRegions();
        int[] r = {0, 0, 0};
        if (vf != null) {
            r = TallView.shiftRing(vf, k, regions);
            fRgDirty.setBoolean(rg, true);
            if (mResetClouds != null) mResetClouds.invoke(rg); // облака OptiFine построены от старой высоты игрока
        }
        long t2 = System.nanoTime();
        lastShiftUs = (t2 - t0) / 1000;
        shifts++;
        System.out.println("[tall] сдвиг " + k + " секц.: существ " + entities.size() + ", чанков " + chunks.size()
                + ", куски: сохранено " + r[0] + ", в перестройку " + r[1] + ", вне мира " + r[2]
                + (regions ? " (Render Regions: перестройка)" : "")
                + "; мкс: чанки " + (t1 - t0) / 1000 + ", отрисовка " + (t2 - t1) / 1000 + ", всего " + lastShiftUs);
    }

    /** OptiFine «Render Regions» хранит геометрию с абсолютной высотой — переставлять нельзя. */
    static boolean optifineRegions() {
        try {
            return (Boolean) Class.forName("Config", true, Launch.classLoader).getMethod("isRenderRegions").invoke(null);
        } catch (Throwable t) {
            return false;
        }
    }

    // ---------- столбцы и секции: очередь, ≤1 мс за кадр ----------

    static final class Pending {
        static final int COL = 0, SEC = 1, UNL = 2;
        final int type, base, epoch;
        final byte[] d;

        Pending(int type, byte[] d, int base, int epoch) {
            this.type = type; this.d = d; this.base = base; this.epoch = epoch;
        }
    }

    static final ArrayDeque<Pending> queue = new ArrayDeque<Pending>();
    static final long BUDGET_NS = 1_000_000L;
    /** пока открыт экран загрузки и 3 с после входа (docs/FAST-START.md Б5): кадры всё равно пустые */
    static final long BUDGET_JOIN_NS = 8_000_000L;

    /** Мир игры сейчас; null — меню. */
    static Object mcWorld() {
        try {
            return fMcWorld.get(fMcInst.get(null));
        } catch (Throwable t) {
            return null;
        }
    }

    /** до этого времени (нс) столбцы применять быстрее: только что был телепорт */
    static long boostUntil;
    /** сколько (нс) можно потратить на землю у цели телепорта разом — она уже пришла */
    static final long BUDGET_TP_NS = 40_000_000L;
    /** столько (нс) за кадр после телепорта: быстрее обычного, но без просадки */
    static final long BUDGET_AFTER_NS = 2_500_000L;

    /** Сейчас придёт телепорт в столбец cx, cz (сервер уже прислал землю вокруг): применить её немедленно. */
    static void teleport(int cx, int cz) {
        ArrayDeque<Pending> near = new ArrayDeque<Pending>();
        for (Iterator<Pending> it = queue.iterator(); it.hasNext(); ) {
            Pending p = it.next();
            if (Math.abs(i32(p.d, 0) - cx) <= 2 && Math.abs(i32(p.d, 4) - cz) <= 2) {
                near.add(p);
                it.remove();
            }
        }
        long now = System.nanoTime();
        boostUntil = now + 1_500_000_000L;
        while (!near.isEmpty()) queue.addFirst(near.pollLast()); // порядок внутри столбца прежний
        columns(BUDGET_TP_NS);
    }

    /** Столбец под точкой ещё не пришёл (наш сервер, высокий клиент). Каждый шаг своего игрока. */
    public static boolean hold(double x, double z) {
        java.lang.ref.WeakReference<Object> s = session;
        if (!ready || s == null || s.get() == null || !TallView.cull) return false;
        try {
            Object world = fMcWorld.get(fMcInst.get(null));
            if (world == null) return false;
            Object prov = fWcProv.get(world);
            Object ch = mProvide.invoke(prov, (int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4);
            return ch == null || ch == fProvBlank.get(prov);
        } catch (Throwable t) {
            return false;
        }
    }

    /** Вызывается каждый кадр (Perf.beforeSwap). */
    static void pump() {
        Join.tick();
        Transfer.pump();
        Dual.pump();
        Scale.pump();
        Arena.pump();
        Pose.pump();
        if (SkyLight.flat) SkyLight.bright(mcWorld());
        if (queue.isEmpty() && ready && (!lightQueue.isEmpty() || SkyLight.enabled)) {
            try {
                Object w = fMcWorld.get(fMcInst.get(null));
                if (w != null) {
                    relight(w);
                    SkyLight.pump(w, BUDGET_NS);
                } else lightQueue.clear();
            } catch (Throwable ignored) {
            }
        }
        columns(Join.boost() ? BUDGET_JOIN_NS : System.nanoTime() < boostUntil ? BUDGET_AFTER_NS : BUDGET_NS);
    }

    /** Применить столбцы из очереди, не дольше budget нс. */
    static void columns(long budget) {
        if (queue.isEmpty() || !ready) return;
        long t0 = System.nanoTime();
        try {
            Object mc = fMcInst.get(null);
            Object world = fMcWorld.get(mc);
            if (world == null) {
                queue.clear();
                return;
            }
            Object prov = fWcProv.get(world);
            Object blank = fProvBlank.get(prov);
            Object rg = fMcRG.get(mc);
            boolean sky = SkyLight.enabled;
            while (!queue.isEmpty() && System.nanoTime() - t0 < budget) {
                Pending p = queue.poll();
                int cx = i32(p.d, 0), cz = i32(p.d, 4);
                if (p.type == Pending.UNL) {
                    detach(prov, blank, cx, cz);
                    mPreChunk.invoke(world, cx, cz, false);
                    TallView.clearRange(cx, cz);
                    continue;
                }
                if (p.epoch != epoch) continue; // окно заменено — сервер пришлёт заново
                Object ch = mProvide.invoke(prov, cx, cz);
                boolean fresh = ch == null || ch == blank;
                if (fresh) {
                    if (p.type != Pending.COL) continue; // секции для незагруженного столбца
                    mPreChunk.invoke(world, cx, cz, true);
                    ch = mProvide.invoke(prov, cx, cz);
                    if (ch == null || ch == blank) continue;
                    attach(world, ch, cx, cz);
                }
                Object[] st = (Object[]) fChStorage.get(ch);
                if (p.type == Pending.COL) Arrays.fill(st, null);
                // режим sao: биом всех столбцов — джунгли (сочная трава и листва); сервер биомы не шлёт, без этого клиент
                // берёт биом своего генератора «flat» — трава серо-бирюзовая
                if (sky && mBiomes != null && p.type == Pending.COL) Arrays.fill((byte[]) mBiomes.invoke(ch), JUNGLE);
                int shift = p.base - (wy >> 4); // секции считались от окна на момент прихода
                int n = p.d[8] & 0xFF, at = 9, lo = Integer.MAX_VALUE, hi = -1;
                for (int s = 0; s < n; s++, at += 8193) {
                    int i = (p.d[at] & 0xFF) + shift;
                    if (i < 0 || i >= st.length) continue;
                    byte[] d = p.d;
                    // секция уже есть (смена блока: сервер шлёт куб целиком) — только отличия, обычным путём игры
                    // (World.setBlockState, как ванильный 0x23): свет и сборка отрисовки не сбрасываются, совпавшее
                    // с предсказанием клиента (поставил/сломал сам) не трогается вовсе — без мигания блоков и теней
                    if (p.type == Pending.SEC && st[i] != null && applyDiff(world, (char[]) mSecData.invoke(st[i]), d, at + 1, cx, i, cz)) continue;
                    Object sec = kSec.newInstance(i << 4, true);
                    char[] data = (char[]) mSecData.invoke(sec);
                    for (int j = 0, a = at + 1; j < 4096; j++, a += 2) data[j] = (char) ((d[a] & 0xFF) | (d[a + 1] & 0xFF) << 8);
                    // свет неба — полный; в режиме sao считается ниже по всему столбцу (SkyLight)
                    if (!sky) Arrays.fill((byte[]) fNibData.get(fSecSky.get(sec)), (byte) 0xFF);
                    findEmitters(data, cx, i, cz); // свет блоков сервер не шлёт — светящиеся досчитаем сами
                    mSecRecount.invoke(sec);
                    st[i] = sec;
                    lo = Math.min(lo, i);
                    hi = Math.max(hi, i);
                }
                if (p.type == Pending.COL) {
                    Join.applied();
                    fChTerrain.setBoolean(ch, true);
                    fChLight.setBoolean(ch, true);
                    // перестроить то, где есть или были блоки (и секцию вокруг); пустое небо перестраивать нечего —
                    // раньше каждый столбец заставлял пересобрать всю высоту, и после телепорта просаживались кадры
                    int[] was = fresh ? null : TallView.range(cx, cz);
                    for (int i = 0; i < st.length; i++) if (st[i] != null) { lo = Math.min(lo, i); hi = Math.max(hi, i); }
                    if (was != null) { lo = Math.min(lo, was[0]); hi = Math.max(hi, was[1]); }
                    else if (!fresh) { lo = 0; hi = st.length - 1; }
                    lo = Math.max(0, lo);
                    hi = Math.min(st.length - 1, hi);
                }
                mHeight.invoke(ch);
                // после Col и после секций, заменённых целиком, — весь столбец; правки по отличиям свет считает сама игра,
                // а пересчёт столбца стёр бы её рассеянный свет под навесами (тени мигали и чернели при каждом блоке)
                if (sky && hi >= lo) SkyLight.column(prov, blank, ch, cx, cz);
                if (hi >= lo) mRgMark.invoke(rg, cx << 4, lo << 4, cz << 4, (cx << 4) + 15, (hi << 4) + 15, (cz << 4) + 15);
                // диапазон высот с блоками — для отсечения пустого в обходе видимости
                int blo = Integer.MAX_VALUE, bhi = Integer.MIN_VALUE;
                for (int i = 0; i < st.length; i++) {
                    if (st[i] != null && !(Boolean) mSecEmpty.invoke(st[i])) {
                        blo = Math.min(blo, i);
                        bhi = i;
                    }
                }
                TallView.setRange(cx, cz, blo, bhi);
                fRgDirty.setBoolean(rg, true);
            }
            relight(world);
            if (sky) SkyLight.pump(world, 0); // только очередь краёв: время кадра уже ушло на столбцы
        } catch (Throwable t) {
            queue.clear();
            System.err.println("[tall] ошибка разбора столбцов: " + t);
            t.printStackTrace();
        }
    }

    static Method mAddEntity;

    /** Столбец выгружается: существа из него остаются в мире (сервер их не убирал) — забыть о них только столбцу. */
    static void detach(Object prov, Object blank, int cx, int cz) throws Exception {
        Object ch = mProvide.invoke(prov, cx, cz);
        if (ch == null || ch == blank) return;
        Object[] lists = (Object[]) fChEntities.get(ch);
        for (int i = 0; i < lists.length; i++) lists[i] = kMulti.newInstance(cEntity);
    }

    /**
     * Столбец появился: кто уже стоит на его месте (игрок, предмет, пришедшие раньше земли) — в его списки. Сама игра
     * добавляет существо, только когда оно переходит в другой столбец: стоящий на месте игрок был невидим.
     */
    static void attach(Object world, Object ch, int cx, int cz) throws Exception {
        if (mAddEntity == null) {
            mAddEntity = cChunk.getMethod("a", cEntity); // Chunk.addEntity
            fPosX = cEntity.getField("s");
            fPosZ = cEntity.getField("u");
        }
        for (Object e : (List<?>) fWorldEntities.get(world))
            if ((int) Math.floor(fPosX.getDouble(e) / 16) == cx && (int) Math.floor(fPosZ.getDouble(e) / 16) == cz) mAddEntity.invoke(ch, e);
    }

    static Field fPosX, fPosZ;

    /** Отличий больше — секцию целиком (редактор, вставка схемы): по одному блоку дольше. */
    static final int DIFF_MAX = 384;
    static Method mSetState, mStateById;

    /**
     * Применить пришедший куб к существующей секции по отличиям. false — отличий слишком много (заменить целиком).
     * Пересчитывает свет сама игра (как при 0x23), поэтому пересчёт столбца SkyLight тут не нужен.
     */
    /** Состояние из секции (id&lt;&lt;4 | meta) → номер для Block.getStateById (id | meta&lt;&lt;12). */
    static int stateId(int v) {
        return (v >> 4) | ((v & 15) << 12);
    }

    static boolean applyDiff(Object world, char[] old, byte[] d, int a, int cx, int sy, int cz) throws Exception {
        int n = 0;
        int[] diff = new int[DIFF_MAX];
        for (int j = 0; j < 4096; j++, a += 2) {
            char v = (char) ((d[a] & 0xFF) | (d[a + 1] & 0xFF) << 8);
            if (v != old[j]) {
                if (n == DIFF_MAX) return false;
                diff[n++] = j << 16 | v;
            }
        }
        if (n == 0) return true;
        if (mSetState == null) {
            ClassLoader cl = Launch.classLoader;
            Class<?> cState = Class.forName("alz", false, cl);
            mSetState = Class.forName("adm", false, cl).getMethod("a", Class.forName("cj", false, cl), cState, int.class);
            mStateById = Class.forName("afh", false, cl).getMethod("d", int.class);
        }
        for (int k = 0; k < n; k++) {
            int j = diff[k] >>> 16, v = diff[k] & 0xFFFF;
            // в секции состояние хранится как id<<4 | meta, а Block.getStateById ждёт id | meta<<12
            Object state = mStateById.invoke(null, stateId(v));
            if (state == null) continue;
            Object pos = kPos.newInstance((cx << 4) + (j & 15), (sy << 4) + (j >> 8), (cz << 4) + ((j >> 4) & 15));
            mSetState.invoke(world, pos, state, 3);
        }
        return true;
    }

    // ---------- свет от светящихся блоков ----------
    // Сервер шлёт свет блоков нулём (полный свет неба). Клиент сам пересчитывает свет только при смене блока, поэтому
    // фонари, факелы, морские фонари в пришедших секциях ничего не освещали (особенно заметно в космосе — там «день»
    // и затенение гранями). Каждый светящийся блок пришедшей секции → World.checkLightFor(BLOCK), когда соседи загружены.

    static boolean[] emits;
    static final java.util.ArrayDeque<long[]> lightQueue = new java.util.ArrayDeque<long[]>();
    static Method mCheckLight;
    static Object skyBlock;

    static void findEmitters(char[] data, int cx, int sy, int cz) throws Exception {
        if (emits == null) {
            ClassLoader cl = Launch.classLoader;
            Class<?> cBlock = Class.forName("afh", false, cl);
            Method byId = cBlock.getMethod("c", int.class), light = cBlock.getMethod("r");
            boolean[] e = new boolean[4096];
            for (int id = 1; id < 4096; id++) {
                Object b = byId.invoke(null, id);
                if (b != null && (Integer) light.invoke(b) > 0) e[id] = true;
            }
            Class<?> sky = Class.forName("ads", false, cl);
            skyBlock = sky.getField("b").get(null);
            mCheckLight = Class.forName("adm", false, cl).getMethod("c", sky, Class.forName("cj", false, cl));
            emits = e;
        }
        for (int j = 0; j < 4096; j++) {
            int id = data[j] >> 4;
            if (id != 0 && emits[id]) lightQueue.add(new long[] {(cx << 4) + (j & 15), (sy << 4) + (j >> 8), (cz << 4) + ((j >> 4) & 15), 0});
        }
    }

    /** Не больше 256 за кадр; checkLightFor = false — соседние чанки ещё не пришли, попробуем позже. */
    static void relight(Object world) {
        if (lightQueue.isEmpty() || mCheckLight == null) return;
        try {
            int n = Math.min(256, lightQueue.size());
            for (int k = 0; k < n; k++) {
                long[] p = lightQueue.poll();
                Object pos = kPos.newInstance((int) p[0], (int) p[1], (int) p[2]);
                // ~10 с ждём соседние чанки, потом бросаем (край загруженной области)
                if (!(Boolean) mCheckLight.invoke(world, skyBlock, pos) && ++p[3] < 600) lightQueue.add(p);
            }
        } catch (Throwable t) {
            lightQueue.clear();
            System.err.println("[tall] свет блоков: " + t);
        }
    }

    // ---------- облака: на настоящей высоте 128 ----------

    /** Вшито в WorldProvider.getCloudHeight: высота облаков в координатах окна. */
    public static float cloudHeight(float h) {
        float py = Planet.cloudY(); // живая планета: облака на Y0 + A + 150
        return (Float.isNaN(py) ? h : py) - wy;
    }

    private Tall() {}
}
