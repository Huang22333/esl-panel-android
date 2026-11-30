package cn.xybcm.eslpanel;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothStatusCodes;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.ParcelUuid;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

@SuppressLint("MissingPermission") // 调用方负责取得系统权限；权限错误通过 Listener 返回。
public final class BleLink {
    public interface Listener {
        void onDevices(List<Device> devices);
        void onLink(String state, Info info);
        void onTask(String message, int progress);
        void onError(String message);
    }

    public static final class Device {
        public final String name, address;
        public final int rssi;

        public Device(String name, String address, int rssi) {
            this.name = name;
            this.address = address;
            this.rssi = rssi;
        }
    }

    public static final class Info {
        public final String boardId, name;
        public final int valueLimit, rectLimit;
        public final boolean indexed4, rectangles;
        public final int[] lights;

        private Info(String boardId, String name, int valueLimit, int rectLimit,
                     boolean indexed4, boolean rectangles, int[] lights) {
            this.boardId = boardId;
            this.name = name;
            this.valueLimit = valueLimit;
            this.rectLimit = rectLimit;
            this.indexed4 = indexed4;
            this.rectangles = rectangles;
            this.lights = lights == null ? null : lights.clone();
        }
    }

    private static UUID uuid(String suffix) {
        return UUID.fromString("8d31a865-ea91-456f-92a3-97e2db49" + suffix);
    }

    private static final UUID SERVICE = uuid("0001");
    private static final UUID TILE = uuid("0002");
    private static final UUID STATUS = uuid("0003");
    private static final UUID ASSET = uuid("0004");
    private static final UUID CONTROL = uuid("0005");
    private static final UUID RECT = uuid("0006");
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private static final int WIDTH = 320, HEIGHT = 240, TILES = 300;
    private static final int DEFAULT_VALUE_LIMIT = 20, MAX_VALUE_LIMIT = 244;
    private static final long GATT_TIMEOUT = 12000, CONNECT_TIMEOUT = 18000;
    private static final long ACK_TIMEOUT = 2500, CODE_TIMEOUT = 90000, SCAN_TIMEOUT = 15000;
    private static final int MAX_ATTEMPTS = 3;
    private static final int UNKNOWN_LEGACY_RECT_LIMIT = 4096;

    private enum State { DISCONNECTED, CONNECTING, READY, CODE_REQUEST, WAIT_CODE, ONLINE, PERSISTENT }
    private enum Kind { CONNECT, DISCOVER, READ, MTU, DESCRIPTOR, WRITE }

    private interface Completion {
        void complete(int status, int number, byte[] value);
    }

    private final class Pending {
        final Kind kind;
        final Object target;
        final Completion done;
        final Runnable timeout;

        Pending(Kind kind, Object target, String label, Completion done) {
            this.kind = kind;
            this.target = target;
            this.done = done;
            timeout = () -> {
                if (pending == this) failLink(label + "超时，连接已结束");
            };
        }
    }

    private final Context context;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final HandlerThread thread = new HandlerThread("ESL BLE");
    private final Handler worker;
    private final AtomicBoolean closed = new AtomicBoolean();

    // 下列连接、任务和扫描状态只由 worker 读写。
    private final Map<String, Device> devices = new HashMap<>();
    private BluetoothLeScanner scanner;
    private ScanCallback scanning;
    private Runnable scanTimeout;
    private BluetoothGatt gatt;
    private Pending pending;
    private State state = State.DISCONNECTED;
    private Device device;
    private Info info;
    private BluetoothGattCharacteristic statusChar, tileChar, rectChar, controlChar, assetChar;
    private String boardId;
    private int valueLimit, rectLimit;
    private boolean indexed4;
    private int[] initialLights;
    private int nextId;
    private long codeDeadline;
    private Runnable codeTimeout;
    private ImageTransfer image;

    public BleLink(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
        thread.start();
        worker = new Handler(thread.getLooper());
    }

    public void scan() { post(this::startScan); }
    public void stopScan() { post(this::endScan); }
    public void connect(Device device) { post(() -> startConnection(device)); }
    public void disconnect() { post(() -> endLink("已断开", "操作已停止", null)); }

    public void close() {
        if (closed.compareAndSet(false, true)) {
            worker.post(() -> {
                endScan();
                endLink("已关闭", "操作已停止", null);
                thread.quitSafely();
            });
        }
    }

    private void post(Runnable task) {
        if (!closed.get()) worker.post(() -> { if (!closed.get()) task.run(); });
    }

    private void emit(Runnable callback) {
        if (!closed.get()) main.post(() -> { if (!closed.get()) callback.run(); });
    }

    private void link(String message, Info current) { emit(() -> listener.onLink(message, current)); }
    private void task(String message, int progress) { emit(() -> listener.onTask(message, progress)); }
    private void error(String message) { emit(() -> listener.onError(message)); }

    private BluetoothAdapter adapter() {
        BluetoothManager manager = (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        if (adapter == null || !adapter.isEnabled()) throw new IllegalStateException("蓝牙未开启或设备不支持 BLE");
        return adapter;
    }

    private void startScan() {
        if (state != State.DISCONNECTED && state != State.READY) {
            error("当前操作期间不能开始扫描");
            return;
        }
        endScan();
        try {
            scanner = adapter().getBluetoothLeScanner();
            if (scanner == null) throw new IllegalStateException("BLE 扫描不可用");
            devices.clear();
            reportDevices();
            ScanCallback callback = new ScanCallback() {
                @Override public void onScanResult(int callbackType, ScanResult result) {
                    post(() -> acceptScan(this, Collections.singletonList(result)));
                }

                @Override public void onBatchScanResults(List<ScanResult> results) {
                    List<ScanResult> snapshot = new ArrayList<>(results);
                    post(() -> acceptScan(this, snapshot));
                }

                @Override public void onScanFailed(int errorCode) {
                    post(() -> {
                        if (scanning != this) return;
                        endScan();
                        error("扫描失败（" + errorCode + "）");
                    });
                }
            };
            scanning = callback;
            scanner.startScan(Collections.singletonList(new ScanFilter.Builder()
                    .setServiceUuid(new ParcelUuid(SERVICE)).build()),
                    new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback);
            scanTimeout = () -> { if (scanning == callback) endScan(); };
            worker.postDelayed(scanTimeout, SCAN_TIMEOUT);
        } catch (RuntimeException ex) {
            endScan();
            error("无法开始扫描：" + describe(ex));
        }
    }

    private void acceptScan(ScanCallback source, List<ScanResult> results) {
        if (scanning != source) return;
        boolean changed = false;
        for (ScanResult result : results) {
            String address = result.getDevice().getAddress();
            String name = result.getScanRecord() == null ? null : result.getScanRecord().getDeviceName();
            Device old = devices.get(address);
            if (name == null || name.isEmpty()) name = old == null ? "ESL-Panel" : old.name;
            int rssi = result.getRssi();
            if (old == null || rssi != old.rssi || !name.equals(old.name)) {
                devices.put(address, new Device(name, address, rssi));
                changed = true;
            }
        }
        if (changed) reportDevices();
    }

    private void reportDevices() {
        List<Device> snapshot = new ArrayList<>(devices.values());
        Collections.sort(snapshot, (a, b) -> {
            int strongerFirst = Integer.compare(b.rssi, a.rssi);
            return strongerFirst != 0 ? strongerFirst : a.address.compareTo(b.address);
        });
        List<Device> result = Collections.unmodifiableList(snapshot);
        emit(() -> listener.onDevices(result));
    }

    private void endScan() {
        ScanCallback callback = scanning;
        BluetoothLeScanner current = scanner;
        scanning = null;
        scanner = null;
        if (scanTimeout != null) worker.removeCallbacks(scanTimeout);
        scanTimeout = null;
        if (current != null && callback != null) {
            try { current.stopScan(callback); } catch (RuntimeException ignored) { }
        }
    }

    private void startConnection(Device selected) {
        if (state != State.DISCONNECTED && state != State.READY) {
            error("请结束当前操作后再连接设备");
            return;
        }
        if (selected == null || selected.address == null) {
            error("请选择要连接的设备");
            return;
        }
        endScan();
        if (gatt != null && selected.address.equals(device.address)) return;
        if (gatt != null) releaseGatt();
        device = selected;
        state = State.CONNECTING;
        valueLimit = DEFAULT_VALUE_LIMIT;
        rectLimit = 0;
        initialLights = null;
        indexed4 = false;
        link("正在连接", null);
        try {
            BluetoothDevice remote = adapter().getRemoteDevice(selected.address);
            gatt = remote.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE);
            if (gatt == null) throw new IllegalStateException("蓝牙系统未建立连接");
            arm(Kind.CONNECT, null, "蓝牙连接", CONNECT_TIMEOUT, (status, unused, value) -> {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    failLink("连接失败" + gattStatus(status));
                    return;
                }
                discover();
            });
        } catch (RuntimeException ex) {
            failLink("连接失败：" + describe(ex));
        }
    }

    private void discover() {
        arm(Kind.DISCOVER, null, "发现服务", GATT_TIMEOUT, (status, unused, value) -> {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                failLink("发现服务失败" + gattStatus(status));
                return;
            }
            BluetoothGattService service = gatt.getService(SERVICE);
            statusChar = service == null ? null : service.getCharacteristic(STATUS);
            if (!supports(statusChar, BluetoothGattCharacteristic.PROPERTY_READ | BluetoothGattCharacteristic.PROPERTY_NOTIFY)
                    || statusChar.getDescriptor(CCCD) == null) {
                failLink("设备缺少可读且支持通知的状态特征");
                return;
            }
            tileChar = writable(service.getCharacteristic(TILE));
            rectChar = writable(service.getCharacteristic(RECT));
            controlChar = writable(service.getCharacteristic(CONTROL));
            assetChar = writable(service.getCharacteristic(ASSET));
            read(statusChar, "读取板 ID", (readStatus, ignored, data) -> {
                PanelProtocol.Status parsed = readStatus == BluetoothGatt.GATT_SUCCESS
                        ? PanelProtocol.status(data) : null;
                if (parsed == null || parsed.boardId == null || parsed.boardId.isEmpty()) {
                    failLink("无法读取有效的板 ID" + gattStatus(readStatus));
                    return;
                }
                boardId = parsed.boardId;
                // 从板端最后一次 ID 向前推进，避免连接建立前遗留的可读状态误认成新 ACK。
                nextId = parsed.id & 0xFFFF;
                readCapabilities();
            });
        });
        if (!gatt.discoverServices()) complete(gatt, Kind.DISCOVER, null, BluetoothGatt.GATT_FAILURE, 0, null);
    }

    private static boolean supports(BluetoothGattCharacteristic characteristic, int properties) {
        return characteristic != null && (characteristic.getProperties() & properties) == properties;
    }

    private static BluetoothGattCharacteristic writable(BluetoothGattCharacteristic characteristic) {
        return supports(characteristic, BluetoothGattCharacteristic.PROPERTY_WRITE) ? characteristic : null;
    }

    private void readCapabilities() {
        if (rectChar == null) {
            readLights();
            return;
        }
        // 旧矩形固件只提供写入，或者对此读取返回 ATT 错误，仍支持 A2。
        rectLimit = UNKNOWN_LEGACY_RECT_LIMIT;
        if (!supports(rectChar, BluetoothGattCharacteristic.PROPERTY_READ)) {
            readLights();
            return;
        }
        read(rectChar, "读取矩形能力", (status, ignored, data) -> {
            if (status == BluetoothGatt.GATT_SUCCESS && data != null && data.length == 4 && data[0] == 1) {
                int advertised = (data[2] & 0xFF) | ((data[3] & 0xFF) << 8);
                rectLimit = Math.min(advertised, UNKNOWN_LEGACY_RECT_LIMIT);
                indexed4 = (data[1] & 1) != 0 && rectLimit >= 8 + WIDTH / 4;
            } else if (status == BluetoothGatt.GATT_SUCCESS) {
                rectLimit = 0;
            }
            readLights();
        });
    }

    private void readLights() {
        if (!supports(controlChar, BluetoothGattCharacteristic.PROPERTY_READ)) {
            negotiateMtu();
            return;
        }
        read(controlChar, "读取灯光", (status, ignored, data) -> {
            if (status == BluetoothGatt.GATT_SUCCESS && data != null && data.length == 5 && data[0] == 1) {
                int[] values = {data[1] & 0xFF, data[2] & 0xFF, data[3] & 0xFF, data[4] & 0xFF};
                if (percent(values[0]) && percent(values[1]) && percent(values[2]) && percent(values[3])) {
                    initialLights = values;
                }
            }
            negotiateMtu();
        });
    }

    private void negotiateMtu() {
        arm(Kind.MTU, null, "协商 MTU", GATT_TIMEOUT, (status, mtu, value) -> {
            if (status == BluetoothGatt.GATT_SUCCESS && mtu >= 23) {
                valueLimit = Math.min(MAX_VALUE_LIMIT, mtu - 3);
            }
            subscribe();
        });
        if (!gatt.requestMtu(247)) complete(gatt, Kind.MTU, null, BluetoothGatt.GATT_FAILURE, 0, null);
    }

    @SuppressWarnings("deprecation")
    private void subscribe() {
        BluetoothGattDescriptor descriptor = statusChar.getDescriptor(CCCD);
        if (!gatt.setCharacteristicNotification(statusChar, true)) {
            failLink("无法启用状态通知");
            return;
        }
        arm(Kind.DESCRIPTOR, descriptor, "订阅状态通知", GATT_TIMEOUT, (status, ignored, value) -> {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                failLink("订阅状态通知失败" + gattStatus(status));
                return;
            }
            boolean rectangles = rectChar != null && (rectLimit >= WIDTH * 2 || indexed4);
            info = new Info(boardId, device.name, valueLimit, rectLimit, indexed4, rectangles, initialLights);
            state = State.READY;
            link("已就绪", info);
        });
        boolean started;
        if (Build.VERSION.SDK_INT >= 33) {
            started = gatt.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                    == BluetoothStatusCodes.SUCCESS;
        } else {
            started = descriptor.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                    && gatt.writeDescriptor(descriptor);
        }
        if (!started) complete(gatt, Kind.DESCRIPTOR, descriptor, BluetoothGatt.GATT_FAILURE, 0, null);
    }

    private void arm(Kind kind, Object target, String label, long timeout, Completion done) {
        if (pending != null) throw new IllegalStateException("已有未完成的 GATT 操作");
        pending = new Pending(kind, target, label, done);
        worker.postDelayed(pending.timeout, timeout);
    }

    private void complete(BluetoothGatt source, Kind kind, Object target, int status, int number, byte[] value) {
        Pending operation = pending;
        if (source != gatt || operation == null || operation.kind != kind || operation.target != target) return;
        pending = null;
        worker.removeCallbacks(operation.timeout);
        runLinkStep(() -> operation.done.complete(status, number, value));
    }

    private void runLinkStep(Runnable step) {
        try { step.run(); } catch (RuntimeException ex) { failLink(describe(ex)); }
    }

    private void read(BluetoothGattCharacteristic characteristic, String label, Completion done) {
        arm(Kind.READ, characteristic, label, GATT_TIMEOUT, done);
        if (!gatt.readCharacteristic(characteristic)) {
            complete(gatt, Kind.READ, characteristic, BluetoothGatt.GATT_FAILURE, 0, null);
        }
    }

    @SuppressWarnings("deprecation")
    private void write(BluetoothGattCharacteristic characteristic, byte[] value, String label, Completion done) {
        if (value == null || value.length == 0 || value.length > valueLimit) {
            throw new IllegalArgumentException("BLE 写入长度超过协商范围");
        }
        arm(Kind.WRITE, characteristic, label, GATT_TIMEOUT, done);
        boolean started;
        if (Build.VERSION.SDK_INT >= 33) {
            started = gatt.writeCharacteristic(characteristic, value, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
                    == BluetoothStatusCodes.SUCCESS;
        } else {
            characteristic.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
            started = characteristic.setValue(value) && gatt.writeCharacteristic(characteristic);
        }
        if (!started) complete(gatt, Kind.WRITE, characteristic, BluetoothGatt.GATT_FAILURE, 0, null);
    }

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt source, int status, int newState) {
            post(() -> {
                if (source != gatt) return;
                if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                    if (state == State.READY && status == BluetoothGatt.GATT_SUCCESS) {
                        endLink("设备已断开", "", null);
                    } else {
                        failLink("蓝牙连接中断" + gattStatus(status));
                    }
                } else if (newState == BluetoothProfile.STATE_CONNECTED) {
                    complete(source, Kind.CONNECT, null, status, 0, null);
                }
            });
        }

        @Override public void onServicesDiscovered(BluetoothGatt source, int status) {
            post(() -> complete(source, Kind.DISCOVER, null, status, 0, null));
        }

        @Override public void onMtuChanged(BluetoothGatt source, int mtu, int status) {
            post(() -> complete(source, Kind.MTU, null, status, mtu, null));
        }

        @Override public void onDescriptorWrite(BluetoothGatt source, BluetoothGattDescriptor descriptor, int status) {
            post(() -> complete(source, Kind.DESCRIPTOR, descriptor, status, 0, null));
        }

        @Override public void onCharacteristicWrite(BluetoothGatt source, BluetoothGattCharacteristic characteristic, int status) {
            post(() -> complete(source, Kind.WRITE, characteristic, status, 0, null));
        }

        @Override @SuppressWarnings("deprecation")
        public void onCharacteristicRead(BluetoothGatt source, BluetoothGattCharacteristic characteristic, int status) {
            // Android 13+ 可能同时分发两个重载，只处理有独立 value 的新回调。
            if (Build.VERSION.SDK_INT < 33) receiveRead(source, characteristic, characteristic.getValue(), status);
        }

        @Override public void onCharacteristicRead(BluetoothGatt source, BluetoothGattCharacteristic characteristic,
                                                   byte[] value, int status) {
            receiveRead(source, characteristic, value, status);
        }

        @Override @SuppressWarnings("deprecation")
        public void onCharacteristicChanged(BluetoothGatt source, BluetoothGattCharacteristic characteristic) {
            if (Build.VERSION.SDK_INT < 33) receiveNotification(source, characteristic, characteristic.getValue());
        }

        @Override public void onCharacteristicChanged(BluetoothGatt source, BluetoothGattCharacteristic characteristic,
                                                      byte[] value) {
            receiveNotification(source, characteristic, value);
        }
    };

    private void receiveRead(BluetoothGatt source, BluetoothGattCharacteristic characteristic, byte[] value, int status) {
        byte[] snapshot = value == null ? null : value.clone();
        post(() -> complete(source, Kind.READ, characteristic, status, 0, snapshot));
    }

    private void receiveNotification(BluetoothGatt source, BluetoothGattCharacteristic characteristic, byte[] value) {
        byte[] snapshot = value == null ? null : value.clone();
        post(() -> {
            if (source == gatt && characteristic == statusChar && image != null) {
                runLinkStep(() -> image.notification(snapshot));
            }
        });
    }

    private void releaseGatt() {
        if (pending != null) worker.removeCallbacks(pending.timeout);
        pending = null;
        clearCodeTimer();
        if (image != null) image.cancelAckWait();
        image = null;
        BluetoothGatt current = gatt;
        gatt = null;
        statusChar = tileChar = rectChar = controlChar = assetChar = null;
        info = null;
        device = null;
        boardId = null;
        state = State.DISCONNECTED;
        if (current != null) {
            try { current.disconnect(); } catch (RuntimeException ignored) { }
            try { current.close(); } catch (RuntimeException ignored) { }
        }
    }

    private void endLink(String linkMessage, String taskMessage, String failure) {
        boolean active = state == State.CODE_REQUEST || state == State.WAIT_CODE
                || state == State.ONLINE || state == State.PERSISTENT;
        releaseGatt();
        link(linkMessage, null);
        if (active) task(taskMessage, -1);
        if (failure != null) error(failure);
    }

    private void failLink(String message) { endLink("已断开", "操作失败", message); }

    private static String describe(RuntimeException ex) {
        if (ex instanceof SecurityException) return "蓝牙权限未授权或已撤销";
        return ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
    }

    private static String gattStatus(int status) {
        return status == BluetoothGatt.GATT_SUCCESS ? "" : String.format(Locale.ROOT, "（GATT 0x%02X）", status);
    }

    private boolean readyFor(BluetoothGattCharacteristic characteristic, String unsupported) {
        if (state != State.READY) {
            error(state == State.WAIT_CODE ? "请先提交验证码或断开连接" : "连接未就绪或正在执行任务");
            return false;
        }
        if (characteristic == null) {
            error(unsupported);
            return false;
        }
        return true;
    }

    private static boolean percent(int value) { return value >= 0 && value <= 100; }

    private void finishOnline(String message, String failure) {
        if (image != null) image.cancelAckWait();
        image = null;
        state = State.READY;
        task(message, -1);
        if (failure != null) error(failure);
    }

    public void clear() {
        post(() -> {
            if (!readyFor(controlChar, "设备不支持清屏")) return;
            state = State.ONLINE;
            task("正在清屏", 0);
            runLinkStep(() -> write(controlChar, new byte[] {1}, "清屏", (status, ignored, data) -> {
                boolean ok = status == BluetoothGatt.GATT_SUCCESS;
                finishOnline(ok ? "已清屏" : "清屏失败", ok ? null : "清屏失败" + gattStatus(status));
            }));
        });
    }

    public void updateLights(int level, int r, int g, int b) {
        post(() -> {
            if (!readyFor(controlChar, "设备不支持灯光设置")) return;
            if (!percent(level) || !percent(r) || !percent(g) || !percent(b)) {
                error("灯光数值须在 0～100 之间");
                return;
            }
            state = State.ONLINE;
            task("正在设置灯光", 0);
            runLinkStep(() -> write(controlChar, new byte[] {2, (byte) level}, "设置背光", (status, ignored, data) -> {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    finishOnline("灯光设置失败", "设置背光失败" + gattStatus(status));
                    return;
                }
                task("正在设置指示灯", 50);
                write(controlChar, new byte[] {3, (byte) r, (byte) g, (byte) b}, "设置指示灯", (rgbStatus, unused, bytes) -> {
                    boolean ok = rgbStatus == BluetoothGatt.GATT_SUCCESS;
                    finishOnline(ok ? "灯光已设置" : "灯光设置失败", ok ? null
                            : "背光已修改，设置指示灯失败" + gattStatus(rgbStatus));
                });
            }));
        });
    }

    public void requestCode() {
        post(() -> {
            if (!readyFor(assetChar, "设备不支持屏显验证码")) return;
            endScan();
            state = State.CODE_REQUEST;
            task("正在请求验证码", 0);
            codeDeadline = SystemClock.elapsedRealtime() + CODE_TIMEOUT;
            runLinkStep(() -> write(assetChar, new byte[] {5}, "请求验证码", (status, ignored, data) -> {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    failLink("请求验证码失败，请等待板端验证码开放后再试" + gattStatus(status));
                    return;
                }
                state = State.WAIT_CODE;
                codeTimeout = () -> { if (state == State.WAIT_CODE) failLink("验证码已过期"); };
                worker.postDelayed(codeTimeout, Math.max(0, codeDeadline - SystemClock.elapsedRealtime()));
                link("等待提交验证码", info);
                task("请输入板上显示的四位验证码", -1);
            }));
        });
    }

    private void clearCodeTimer() {
        if (codeTimeout != null) worker.removeCallbacks(codeTimeout);
        codeTimeout = null;
        codeDeadline = 0;
    }

    public void uploadOffline(String code, short[] landscapeRgb565) {
        short[] pixels = snapshotImage(landscapeRgb565);
        post(() -> {
            if (!awaitingCode()) return;
            if (pixels == null) {
                error("离线图片须是 320×240 横屏 RGB565");
                return;
            }
            startPersistent(code, "离线底图", () -> PanelProtocol.offline(pixels, valueLimit),
                    40 + (WIDTH * HEIGHT * 2 + valueLimit - 6) / (valueLimit - 5));
        });
    }

    public void setBootTime(String code, int durationMs) {
        post(() -> {
            if (!awaitingCode()) return;
            if (durationMs < 0 || durationMs > 10000) {
                error("停留时间须在 0～10000 毫秒之间");
                return;
            }
            startPersistent(code, "开机停留时间", () -> PanelProtocol.boot(durationMs, valueLimit),
                    3 + (22 + valueLimit - 4) / (valueLimit - 3));
        });
    }

    private boolean awaitingCode() {
        if (state != State.WAIT_CODE) {
            error("请在当前连接上先请求验证码");
            return false;
        }
        if (SystemClock.elapsedRealtime() >= codeDeadline) {
            failLink("验证码已过期");
            return false;
        }
        return true;
    }

    // 独立接口兼容 API 23，无需 java.util.function。
    private interface AssetPackets { Iterable<byte[]> get(); }

    private void startPersistent(String code, String label, AssetPackets factory, int total) {
        final byte[] auth;
        try {
            if (code == null || !code.matches("[0-9]{4}")) throw new IllegalArgumentException("验证码须为四位数字");
            auth = PanelProtocol.auth(code);
        } catch (RuntimeException ex) {
            error(describe(ex));
            return;
        }
        clearCodeTimer();
        state = State.PERSISTENT;
        link("正在提交" + label, info);
        task("正在验证屏显码", 0);
        runLinkStep(() -> write(assetChar, auth, "提交验证码", (status, ignored, data) -> {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                failLink(status == 0x08 ? "验证码错误或已过期" : "验证码提交失败" + gattStatus(status));
                return;
            }
            writeAsset(factory.get().iterator(), label, 0, total);
        }));
    }

    private void writeAsset(Iterator<byte[]> packets, String label, int sent, int total) {
        if (!packets.hasNext()) {
            endLink("设置完成，已断开", label + "已保存", null);
            return;
        }
        int progress = Math.min(99, sent * 100 / total);
        if (sent == 0 || progress != Math.min(99, (sent - 1) * 100 / total)) {
            task("正在保存" + label, progress);
        }
        write(assetChar, packets.next(), "保存" + label, (status, ignored, data) -> {
            if (status == BluetoothGatt.GATT_SUCCESS) writeAsset(packets, label, sent + 1, total);
            else failLink("保存" + label + "失败" + gattStatus(status));
        });
    }

    private static short[] snapshotImage(short[] pixels) {
        return pixels != null && pixels.length == WIDTH * HEIGHT ? pixels.clone() : null;
    }

    public void sendImage(short[] landscapeRgb565, boolean fourColors) {
        short[] pixels = snapshotImage(landscapeRgb565);
        post(() -> {
            boolean useFourColors = fourColors && indexed4;
            int stripHeight = useFourColors ? ((rectLimit - 8) * 4) / WIDTH : rectLimit / (WIDTH * 2);
            boolean rectangles = rectChar != null && stripHeight > 0;
            BluetoothGattCharacteristic target = rectangles ? rectChar : tileChar;
            if (!readyFor(target, "设备不支持当前在线像素模式")) return;
            if (pixels == null) {
                error("在线图片须是 320×240 横屏 RGB565");
                return;
            }
            state = State.ONLINE;
            task("正在发送图片", 0);
            image = new ImageTransfer(pixels, target, rectangles ? Math.min(stripHeight, HEIGHT) : 0, useFourColors);
            runLinkStep(image::startObject);
        });
    }

    private int newId() {
        nextId = (nextId % 65535) + 1;
        return nextId;
    }

    private final class ImageTransfer {
        final short[] pixels;
        final BluetoothGattCharacteristic target;
        final int stripHeight;
        final boolean fourColors;
        final int total;
        int object, attempt, id, index, packet;
        List<byte[]> packets;
        boolean finalWriteStarted, finalWriteDone, readingBack;
        PanelProtocol.Status earlyAck;
        Runnable ackTimeout;

        ImageTransfer(short[] pixels, BluetoothGattCharacteristic target, int stripHeight, boolean fourColors) {
            this.pixels = pixels;
            this.target = target;
            this.stripHeight = stripHeight;
            this.fourColors = fourColors;
            total = stripHeight == 0 ? TILES : (HEIGHT + stripHeight - 1) / stripHeight;
        }

        void startObject() {
            id = newId();
            attempt++;
            packet = 0;
            finalWriteStarted = finalWriteDone = readingBack = false;
            earlyAck = null;
            if (stripHeight == 0) {
                index = object;
                packets = PanelProtocol.tile(pixels, object, id, valueLimit);
            } else {
                index = 0xFFFF;
                int y = object * stripHeight;
                packets = PanelProtocol.rectangle(pixels, y, Math.min(stripHeight, HEIGHT - y),
                        id, valueLimit, fourColors);
            }
            if (packets.isEmpty()) throw new IllegalStateException("像素分片为空");
            writePacket();
        }

        void writePacket() {
            finalWriteStarted = packet == packets.size() - 1;
            write(target, packets.get(packet++), "写入像素分片", (status, ignored, data) -> {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    retry("写入像素分片失败" + gattStatus(status));
                } else if (!finalWriteStarted) {
                    writePacket();
                } else {
                    finalWriteDone = true;
                    if (earlyAck != null) {
                        applyAck(earlyAck);
                    } else {
                        int waitingId = id;
                        ackTimeout = () -> {
                            if (image == this && id == waitingId) runLinkStep(this::readBack);
                        };
                        worker.postDelayed(ackTimeout, ACK_TIMEOUT);
                    }
                }
            });
        }

        PanelProtocol.Status matching(byte[] value) {
            PanelProtocol.Status candidate = PanelProtocol.status(value);
            if (candidate == null || candidate.id != id || candidate.index != index
                    || !boardId.equals(candidate.boardId) || (candidate.result != 1 && candidate.result != 2)) {
                return null;
            }
            return candidate;
        }

        void notification(byte[] value) {
            if (!finalWriteStarted) return;
            PanelProtocol.Status ack = matching(value);
            if (ack == null) return;
            if (!finalWriteDone || readingBack) {
                if (earlyAck == null) earlyAck = ack;
                return;
            }
            applyAck(ack);
        }

        void readBack() {
            cancelAckWait();
            readingBack = true;
            read(statusChar, "读取绘制确认", (status, ignored, value) -> {
                readingBack = false;
                PanelProtocol.Status ack = status == BluetoothGatt.GATT_SUCCESS ? matching(value) : null;
                if (earlyAck != null) ack = earlyAck;
                if (ack == null) retry("未收到匹配的绘制确认");
                else applyAck(ack);
            });
        }

        void applyAck(PanelProtocol.Status ack) {
            cancelAckWait();
            if (ack.result == 2) {
                retry("设备拒绝像素数据");
                return;
            }
            object++;
            attempt = 0;
            task("正在发送图片", object * 100 / total);
            if (object == total) finishOnline("图片已发送", null);
            else startObject();
        }

        void retry(String reason) {
            cancelAckWait();
            if (attempt >= MAX_ATTEMPTS) finishOnline("发送失败", reason + "，画面可能只更新了一部分");
            else startObject();
        }

        void cancelAckWait() {
            if (ackTimeout != null) worker.removeCallbacks(ackTimeout);
            ackTimeout = null;
        }
    }
}
