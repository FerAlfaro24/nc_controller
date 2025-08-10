package com.naboocustoms.app

import android.Manifest
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import java.io.IOException
import java.util.*

class MainActivity: FlutterActivity() {
    private val CHANNEL = "nc_bluetooth"
    private val REQUEST_ENABLE_BT = 1
    private val REQUEST_PERMISSIONS = 2

    private lateinit var bluetoothAdapter: BluetoothAdapter
    private var bluetoothSocket: BluetoothSocket? = null
    private var bluetoothLeScanner: BluetoothLeScanner? = null
    private var bluetoothGatt: BluetoothGatt? = null
    private var isScanning = false
    private var scanCallback: ScanCallback? = null

    private lateinit var methodChannel: MethodChannel
    private val handler = Handler(Looper.getMainLooper())

    // UUID para servicio serie clásico (HC-05/HC-06)
    private val MY_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    // UUIDs para BLE (HC-05 clones pueden usar diferentes UUIDs)
    private val BLE_SERVICE_UUIDS = listOf(
        UUID.fromString("6E400001-B5A3-F393-E0A9-E50E24DCCA9E"), // Nordic UART
        UUID.fromString("0000FFE0-0000-1000-8000-00805F9B34FB"), // HC-05 BLE común
        UUID.fromString("0000FFF0-0000-1000-8000-00805F9B34FB"), // Otro común
    )

    private val BLE_CHARACTERISTIC_UUIDS_TX = listOf(
        UUID.fromString("6E400002-B5A3-F393-E0A9-E50E24DCCA9E"), // Nordic TX
        UUID.fromString("0000FFE1-0000-1000-8000-00805F9B34FB"), // HC-05 TX
        UUID.fromString("0000FFF1-0000-1000-8000-00805F9B34FB"), // Otro TX
    )

    private val BLE_CHARACTERISTIC_UUIDS_RX = listOf(
        UUID.fromString("6E400003-B5A3-F393-E0A9-E50E24DCCA9E"), // Nordic RX
        UUID.fromString("0000FFE1-0000-1000-8000-00805F9B34FB"), // HC-05 RX (mismo que TX)
        UUID.fromString("0000FFF2-0000-1000-8000-00805F9B34FB"), // Otro RX
    )

    private var bleWriteCharacteristic: BluetoothGattCharacteristic? = null

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)

        methodChannel = MethodChannel(flutterEngine.dartExecutor.binaryMessenger, CHANNEL)
        methodChannel.setMethodCallHandler { call, result ->
            when (call.method) {
                "isBluetoothEnabled" -> {
                    result.success(isBluetoothEnabled())
                }
                "enableBluetooth" -> {
                    enableBluetooth()
                    result.success(true)
                }
                "getPairedDevices" -> {
                    val pairedDevices = getPairedDevices()
                    result.success(pairedDevices)
                }
                "startDiscovery" -> {
                    val deviceType = call.argument<String>("deviceType") ?: "both"
                    startDiscovery(deviceType)
                    result.success(true)
                }
                "stopDiscovery" -> {
                    stopDiscovery()
                    result.success(true)
                }
                "connectToDevice" -> {
                    val address = call.argument<String>("address")
                    val type = call.argument<String>("type")
                    if (address != null && type != null) {
                        connectToDevice(address, type)
                        result.success(true)
                    } else {
                        result.error("INVALID_ARGS", "Address or type is null", null)
                    }
                }
                "disconnect" -> {
                    disconnect()
                    result.success(true)
                }
                "sendData" -> {
                    val data = call.argument<String>("data")
                    if (data != null) {
                        val success = sendData(data)
                        result.success(success)
                    } else {
                        result.error("INVALID_ARGS", "Data is null", null)
                    }
                }
                else -> {
                    result.notImplemented()
                }
            }
        }

        initializeBluetooth()
    }

    private fun initializeBluetooth() {
        val bluetoothManager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        bluetoothAdapter = bluetoothManager.adapter

        if (bluetoothAdapter != null) {
            bluetoothLeScanner = bluetoothAdapter.bluetoothLeScanner
        }
    }

    private fun isBluetoothEnabled(): Boolean {
        return ::bluetoothAdapter.isInitialized && bluetoothAdapter.isEnabled
    }

    private fun enableBluetooth() {
        if (!isBluetoothEnabled()) {
            val enableBtIntent = Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
            if (hasBluetoothPermissions()) {
                startActivityForResult(enableBtIntent, REQUEST_ENABLE_BT)
            }
        }
    }

    private fun getPairedDevices(): List<Map<String, Any>> {
        val pairedDevicesList = mutableListOf<Map<String, Any>>()

        try {
            if (hasBluetoothPermissions()) {
                val pairedDevices = bluetoothAdapter.bondedDevices

                for (device in pairedDevices) {
                    val deviceInfo = mapOf(
                        "name" to (device.name ?: "Dispositivo emparejado"),
                        "address" to device.address,
                        "type" to "classic", // Los dispositivos emparejados suelen ser clásicos
                        "isPaired" to true
                    )
                    pairedDevicesList.add(deviceInfo)
                }
            }
        } catch (e: SecurityException) {
            // Error de permisos
        }

        return pairedDevicesList
    }

    private fun hasBluetoothPermissions(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH) == PackageManager.PERMISSION_GRANTED &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_ADMIN) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun startDiscovery(deviceType: String) {
        if (!hasBluetoothPermissions()) {
            requestBluetoothPermissions()
            return
        }

        if (!isBluetoothEnabled()) {
            enableBluetooth()
            return
        }

        when (deviceType) {
            "classic" -> startClassicDiscovery()
            "ble" -> startBleDiscovery()
            else -> {
                startClassicDiscovery()
                startBleDiscovery()
            }
        }

        // Detener automáticamente después de 30 segundos
        handler.postDelayed({
            stopDiscovery()
        }, 30000)
    }

    private fun requestBluetoothPermissions() {
        val permissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_ADVERTISE,
                Manifest.permission.ACCESS_FINE_LOCATION
            )
        } else {
            arrayOf(
                Manifest.permission.BLUETOOTH,
                Manifest.permission.BLUETOOTH_ADMIN,
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        }

        ActivityCompat.requestPermissions(this, permissions, REQUEST_PERMISSIONS)
    }

    private fun startClassicDiscovery() {
        try {
            if (ActivityCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED) {
                if (bluetoothAdapter.isDiscovering) {
                    bluetoothAdapter.cancelDiscovery()
                }

                // Registrar receiver antes de iniciar discovery
                val filter = IntentFilter(BluetoothDevice.ACTION_FOUND)
                registerReceiver(bluetoothReceiver, filter)

                val started = bluetoothAdapter.startDiscovery()
                if (!started) {
                    unregisterReceiver(bluetoothReceiver)
                }
            }
        } catch (e: SecurityException) {
            // Manejo de error de permisos
        }
    }

    private fun startBleDiscovery() {
        try {
            if (!isScanning && bluetoothLeScanner != null) {
                isScanning = true

                scanCallback = object : ScanCallback() {
                    override fun onScanResult(callbackType: Int, result: ScanResult) {
                        super.onScanResult(callbackType, result)

                        val device = result.device
                        val deviceName = if (ActivityCompat.checkSelfPermission(
                                this@MainActivity,
                                Manifest.permission.BLUETOOTH_CONNECT
                            ) == PackageManager.PERMISSION_GRANTED
                        ) {
                            device.name ?: "Dispositivo BLE"
                        } else {
                            "Dispositivo BLE"
                        }

                        val deviceInfo = mapOf(
                            "name" to deviceName,
                            "address" to device.address,
                            "type" to "ble",
                            "rssi" to result.rssi,
                            "isPaired" to false
                        )

                        handler.post {
                            methodChannel.invokeMethod("onDeviceFound", deviceInfo)
                        }
                    }

                    override fun onScanFailed(errorCode: Int) {
                        super.onScanFailed(errorCode)
                        isScanning = false
                        scanCallback = null
                    }
                }

                if (ActivityCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED) {
                    bluetoothLeScanner?.startScan(scanCallback)
                }
            }
        } catch (e: SecurityException) {
            isScanning = false
            scanCallback = null
        }
    }

    private fun stopDiscovery() {
        try {
            // Parar discovery clásico
            if (ActivityCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED) {
                if (bluetoothAdapter.isDiscovering) {
                    bluetoothAdapter.cancelDiscovery()
                }
            }

            // Desregistrar receiver
            try {
                unregisterReceiver(bluetoothReceiver)
            } catch (e: IllegalArgumentException) {
                // Receiver no estaba registrado
            }

            // Parar discovery BLE
            if (isScanning && bluetoothLeScanner != null && scanCallback != null) {
                if (ActivityCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED) {
                    bluetoothLeScanner?.stopScan(scanCallback)
                }
                isScanning = false
                scanCallback = null
            }
        } catch (e: SecurityException) {
            // Manejo de error de permisos
        }
    }

    // 🚀 MÉTODO CON DEBUG - Vamos a ver exactamente qué está pasando
    private fun connectToDevice(address: String, type: String) {
        if (!hasBluetoothPermissions()) {
            methodChannel.invokeMethod("onConnectionStateChanged", "error")
            return
        }

        println("🔍 DEBUG: Conectando a $address - Tipo: $type")
        methodChannel.invokeMethod("onConnectionStateChanged", "connecting")

        Thread {
            try {
                // 🆕 VERIFICAR si el dispositivo ya está emparejado
                val isPaired = isDevicePaired(address)
                val isYourHC05 = isYourSpecificHC05(address)

                println("🔍 DEBUG: Dispositivo emparejado: $isPaired, Es tu HC-05: $isYourHC05")

                if (isYourHC05) {
                    // Tu HC-05 específico - ir DIRECTO a BLE
                    println("🔍 DEBUG: Yendo directo a BLE para tu HC-05")
                    connectBle(address)
                } else {
                    // Otros dispositivos - usar método original
                    when (type) {
                        "classic" -> {
                            println("🔍 DEBUG: Intentando conexión Classic")
                            connectClassic(address)
                        }
                        "ble" -> {
                            println("🔍 DEBUG: Intentando conexión BLE")
                            connectBle(address)
                        }
                        else -> {
                            println("🔍 DEBUG: Tipo desconocido, probando Classic primero")
                            connectClassic(address)
                        }
                    }
                }
            } catch (e: Exception) {
                println("🔍 DEBUG: Error en connectToDevice: $e")
                handler.post {
                    methodChannel.invokeMethod("onConnectionStateChanged", "error")
                }
            }
        }.start()
    }

    // 🆕 VERIFICAR si dispositivo está emparejado
    private fun isDevicePaired(address: String): Boolean {
        return try {
            if (hasBluetoothPermissions()) {
                val pairedDevices = bluetoothAdapter.bondedDevices
                pairedDevices.any { it.address == address }
            } else {
                false
            }
        } catch (e: SecurityException) {
            false
        }
    }

    // 🆕 DETECCIÓN de tu HC-05 específico (MAC ACTUALIZADA)
    private fun isYourSpecificHC05(address: String): Boolean {
        // Detectar por dirección MAC REAL de tu HC-05
        return address.equals("5D:C3:B4:61:A6:D5", ignoreCase = true) ||
                // O por prefijo común de HC-05 clones
                address.startsWith("5D:C3:B4", ignoreCase = true) ||
                address.startsWith("98:D3", ignoreCase = true)
    }

    // 🚀 TU MÉTODO ORIGINAL QUE FUNCIONABA - Con fallback automático a BLE
    private fun connectClassic(address: String) {
        try {
            // Parar discovery antes de conectar
            if (ActivityCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED) {
                if (bluetoothAdapter.isDiscovering) {
                    bluetoothAdapter.cancelDiscovery()
                }
            }

            val device = bluetoothAdapter.getRemoteDevice(address)

            if (ActivityCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
                // Intentar múltiples métodos de conexión
                bluetoothSocket = try {
                    device.createRfcommSocketToServiceRecord(MY_UUID)
                } catch (e: Exception) {
                    // Fallback: usar reflexión para crear socket inseguro
                    device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                        .invoke(device, 1) as BluetoothSocket
                }

                // Conectar
                bluetoothSocket?.connect()

                handler.post {
                    methodChannel.invokeMethod("onConnectionStateChanged", "connected")
                }

                // Iniciar thread de lectura
                startReadingThread()
            }
        } catch (e: IOException) {
            // 🚀 OPTIMIZACIÓN MÍNIMA: Delay más corto antes de probar BLE
            handler.postDelayed({
                methodChannel.invokeMethod("onConnectionStateChanged", "connecting")
                connectBle(address)
            }, 300) // Reducido de ~1 segundo a 300ms
        } catch (e: SecurityException) {
            handler.post {
                methodChannel.invokeMethod("onConnectionStateChanged", "error")
            }
        }
    }

    // 🚀 TU MÉTODO ORIGINAL QUE FUNCIONABA - Sin cambios mayores
    private fun connectBle(address: String) {
        try {
            val device = bluetoothAdapter.getRemoteDevice(address)

            val gattCallback = object : BluetoothGattCallback() {
                override fun onConnectionStateChange(gatt: BluetoothGatt?, status: Int, newState: Int) {
                    when (newState) {
                        BluetoothProfile.STATE_CONNECTED -> {
                            bluetoothGatt = gatt
                            handler.post {
                                methodChannel.invokeMethod("onConnectionStateChanged", "connected")
                            }
                            // Descubrir servicios
                            if (ActivityCompat.checkSelfPermission(this@MainActivity, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
                                // 🚀 OPTIMIZACIÓN MÍNIMA: Delay ligeramente reducido
                                handler.postDelayed({
                                    gatt?.discoverServices()
                                }, 200) // Reducido de inmediato a 200ms para estabilidad
                            }
                        }
                        BluetoothProfile.STATE_DISCONNECTED -> {
                            bluetoothGatt?.close()
                            bluetoothGatt = null
                            bleWriteCharacteristic = null
                            handler.post {
                                methodChannel.invokeMethod("onConnectionStateChanged", "disconnected")
                            }
                        }
                    }
                }

                override fun onServicesDiscovered(gatt: BluetoothGatt?, status: Int) {
                    if (status == BluetoothGatt.GATT_SUCCESS) {
                        // BUSCAR EN MÚLTIPLES UUIDs POSIBLES
                        var foundService = false
                        var foundTxCharacteristic = false

                        // Buscar servicio
                        for (serviceUuid in BLE_SERVICE_UUIDS) {
                            val service = gatt?.getService(serviceUuid)
                            if (service != null) {
                                foundService = true

                                // Buscar característica TX (para escribir)
                                for (txUuid in BLE_CHARACTERISTIC_UUIDS_TX) {
                                    val txCharacteristic = service.getCharacteristic(txUuid)
                                    if (txCharacteristic != null) {
                                        bleWriteCharacteristic = txCharacteristic
                                        foundTxCharacteristic = true
                                        break
                                    }
                                }

                                // Buscar característica RX (para leer/notificaciones)
                                for (rxUuid in BLE_CHARACTERISTIC_UUIDS_RX) {
                                    val rxCharacteristic = service.getCharacteristic(rxUuid)
                                    if (rxCharacteristic != null && ActivityCompat.checkSelfPermission(this@MainActivity, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
                                        // Habilitar notificaciones
                                        gatt?.setCharacteristicNotification(rxCharacteristic, true)

                                        // Configurar descriptor para notificaciones
                                        val descriptor = rxCharacteristic.getDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb"))
                                        if (descriptor != null) {
                                            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                                            gatt?.writeDescriptor(descriptor)
                                        }
                                        break
                                    }
                                }

                                if (foundTxCharacteristic) break
                            }
                        }

                        if (!foundService || !foundTxCharacteristic) {
                            handler.post {
                                methodChannel.invokeMethod("onConnectionStateChanged", "error")
                            }
                        }
                    }
                }

                override fun onCharacteristicWrite(gatt: BluetoothGatt?, characteristic: BluetoothGattCharacteristic?, status: Int) {
                    // Manejo de escritura de características
                }

                override fun onCharacteristicChanged(gatt: BluetoothGatt?, characteristic: BluetoothGattCharacteristic?) {
                    characteristic?.value?.let { data ->
                        val receivedData = String(data)
                        handler.post {
                            methodChannel.invokeMethod("onDataReceived", receivedData)
                        }
                    }
                }
            }

            if (ActivityCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
                bluetoothGatt = device.connectGatt(this, false, gattCallback)
            }
        } catch (e: Exception) {
            handler.post {
                methodChannel.invokeMethod("onConnectionStateChanged", "error")
            }
        }
    }

    private fun startReadingThread() {
        Thread {
            val buffer = ByteArray(1024)
            var bytes: Int

            try {
                val inputStream = bluetoothSocket?.inputStream
                while (bluetoothSocket?.isConnected == true) {
                    bytes = inputStream?.read(buffer) ?: -1
                    if (bytes > 0) {
                        val receivedData = String(buffer, 0, bytes)
                        handler.post {
                            methodChannel.invokeMethod("onDataReceived", receivedData)
                        }
                    }
                }
            } catch (e: IOException) {
                // Conexión perdida
                handler.post {
                    methodChannel.invokeMethod("onConnectionStateChanged", "disconnected")
                }
            }
        }.start()
    }

    private fun disconnect() {
        try {
            // Desconectar Bluetooth clásico
            bluetoothSocket?.close()
            bluetoothSocket = null

            // Desconectar BLE
            if (ActivityCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
                bluetoothGatt?.disconnect()
                bluetoothGatt?.close()
                bluetoothGatt = null
                bleWriteCharacteristic = null
            }

            methodChannel.invokeMethod("onConnectionStateChanged", "disconnected")
        } catch (e: IOException) {
            methodChannel.invokeMethod("onConnectionStateChanged", "error")
        } catch (e: SecurityException) {
            methodChannel.invokeMethod("onConnectionStateChanged", "error")
        }
    }

    private fun sendData(data: String): Boolean {
        return try {
            // Enviar por Bluetooth clásico
            if (bluetoothSocket?.isConnected == true) {
                bluetoothSocket?.outputStream?.write(data.toByteArray())
                bluetoothSocket?.outputStream?.flush()
                return true
            }

            // Enviar por BLE
            if (bluetoothGatt != null && bleWriteCharacteristic != null) {
                if (ActivityCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
                    bleWriteCharacteristic?.value = data.toByteArray()
                    val success = bluetoothGatt?.writeCharacteristic(bleWriteCharacteristic) ?: false
                    return success
                }
            }

            false
        } catch (e: IOException) {
            false
        } catch (e: SecurityException) {
            false
        }
    }

    // Broadcast receiver para dispositivos clásicos encontrados
    private val bluetoothReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    val device: BluetoothDevice? = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    val rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE).toInt()

                    device?.let {
                        val deviceName = if (ActivityCompat.checkSelfPermission(
                                this@MainActivity,
                                Manifest.permission.BLUETOOTH_CONNECT
                            ) == PackageManager.PERMISSION_GRANTED
                        ) {
                            device.name ?: "Dispositivo Bluetooth"
                        } else {
                            "Dispositivo Bluetooth"
                        }

                        val deviceInfo = mapOf(
                            "name" to deviceName,
                            "address" to device.address,
                            "type" to "classic",
                            "rssi" to rssi,
                            "isPaired" to false
                        )

                        methodChannel.invokeMethod("onDeviceFound", deviceInfo)
                    }
                }
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)

        when (requestCode) {
            REQUEST_PERMISSIONS -> {
                val allGranted = grantResults.all { it == PackageManager.PERMISSION_GRANTED }
                if (allGranted) {
                    // Permisos concedidos, se puede usar Bluetooth
                } else {
                    // Permisos denegados
                    methodChannel.invokeMethod("onConnectionStateChanged", "error")
                }
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)

        when (requestCode) {
            REQUEST_ENABLE_BT -> {
                if (resultCode == RESULT_OK) {
                    // Bluetooth habilitado
                } else {
                    // Usuario canceló la habilitación de Bluetooth
                    methodChannel.invokeMethod("onConnectionStateChanged", "error")
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        stopDiscovery()
        disconnect()
    }
}