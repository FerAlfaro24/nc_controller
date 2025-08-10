import 'dart:async';
import 'dart:io';
import 'package:flutter/services.dart';
import 'package:permission_handler/permission_handler.dart';

enum BluetoothConnectionState {
  disconnected,
  connecting,
  connected,
  error,
}

enum BluetoothDeviceType {
  classic, // HC-05, HC-06
  ble,     // Bluetooth Low Energy
  unknown, // Tipo desconocido
}

class BluetoothDevice {
  final String name;
  final String address;
  final BluetoothDeviceType type;
  final int? rssi;
  final bool isConnected;
  final bool isPaired;

  BluetoothDevice({
    required this.name,
    required this.address,
    required this.type,
    this.rssi,
    this.isConnected = false,
    this.isPaired = false,
  });

  bool get isHcModule =>
      name.toLowerCase().contains('hc-') ||
          name.toLowerCase().contains('bt-') ||
          address.startsWith('98:D3') ||
          address.startsWith('00:14:03');

  @override
  String toString() =>
      'BluetoothDevice(name: $name, address: $address, type: $type, paired: $isPaired)';
}

class ComandosBluetooth {
  static const String LED_ENCENDER = "1";
  static const String LED_APAGAR = "0";

  static String ledComando(int numeroLed, bool encender) {
    return "LED${numeroLed}${encender ? '1' : '0'}";
  }

  static const String MUSICA_PLAY = "PLAY";
  static const String MUSICA_STOP = "STOP";
  static const String MUSICA_PAUSE = "PAUSE";
  static const String MUSICA_NEXT = "NEXT";
  static const String MUSICA_PREV = "PREV";

  static String reproducirCancion(int numeroCancion) {
    return "SONG$numeroCancion";
  }

  static const String HUMO_ENCENDER = "SMOKE1";
  static const String HUMO_APAGAR = "SMOKE0";

  static const String OBTENER_ESTADO = "STATUS";
  static const String TEST_CONEXION = "PING";
}

class BluetoothService {
  static final BluetoothService _instance = BluetoothService._internal();
  factory BluetoothService() => _instance;
  BluetoothService._internal();

  static const MethodChannel _methodChannel = MethodChannel('nc_bluetooth');

  final StreamController<BluetoothConnectionState> _connectionStateController =
  StreamController<BluetoothConnectionState>.broadcast();
  final StreamController<List<BluetoothDevice>> _devicesController =
  StreamController<List<BluetoothDevice>>.broadcast();
  final StreamController<String> _dataController =
  StreamController<String>.broadcast();
  final StreamController<bool> _discoveringController =
  StreamController<bool>.broadcast();

  BluetoothConnectionState _currentState = BluetoothConnectionState.disconnected;
  BluetoothDevice? _connectedDevice;
  List<BluetoothDevice> _discoveredDevices = [];

  String? _targetDeviceName;

  // Tipo requerido por defecto: BLE
  BluetoothDeviceType _requiredType = BluetoothDeviceType.ble;

  Completer<bool>? _connectCompleter;
  Timer? _connectTimer;
  Timer? _discoveryAutoStopTimer;

  Stream<BluetoothConnectionState> get connectionState =>
      _connectionStateController.stream;
  Stream<List<BluetoothDevice>> get discoveredDevices => _devicesController.stream;
  Stream<String> get dataReceived => _dataController.stream;
  Stream<bool> get isDiscovering => _discoveringController.stream;

  BluetoothConnectionState get currentState => _currentState;
  BluetoothDevice? get connectedDevice => _connectedDevice;
  bool get isConnected => _currentState == BluetoothConnectionState.connected;
  bool get isConnecting => _currentState == BluetoothConnectionState.connecting;
  String? get targetDeviceName => _targetDeviceName;
  BluetoothDeviceType get requiredType => _requiredType;

  void setTargetDeviceName(String targetName) {
    _targetDeviceName = targetName;
    _discoveredDevices.clear();
    _devicesController.add(List.from(_discoveredDevices));
    print('🎯 Nombre del dispositivo objetivo configurado: $_targetDeviceName');
  }

  // Configurar el tipo requerido globalmente (BLE por defecto)
  void setRequiredType(BluetoothDeviceType type) {
    _requiredType = type;
    print('🎚️ Tipo requerido configurado: ${_requiredType.name.toUpperCase()}');
  }

  Future<bool> initialize() async {
    try {
      print('🔵 Inicializando servicio Bluetooth...');

      if (!await _requestPermissions()) {
        print('❌ Permisos de Bluetooth denegados');
        return false;
      }

      if (!await isBluetoothEnabled()) {
        print('❌ Bluetooth no está habilitado');
        return false;
      }

      _methodChannel.setMethodCallHandler(_handleMethodCall);

      print('✅ Servicio Bluetooth inicializado');
      return true;
    } catch (e) {
      print('❌ Error inicializando Bluetooth: $e');
      return false;
    }
  }

  Future<bool> _requestPermissions() async {
    try {
      if (Platform.isAndroid) {
        final statuses = await [
          Permission.bluetoothScan,
          Permission.bluetoothConnect,
          Permission.location,
        ].request();

        final scanGranted = statuses[Permission.bluetoothScan]?.isGranted ?? false;
        final connectGranted = statuses[Permission.bluetoothConnect]?.isGranted ?? false;
        final locationGranted = statuses[Permission.location]?.isGranted ?? false;

        print('🔵 Verificación de Permisos:');
        print('   - Búsqueda (Scan): ${scanGranted ? 'CONCEDIDO' : 'DENEGADO'}');
        print('   - Conexión (Connect): ${connectGranted ? 'CONCEDIDO' : 'DENEGADO'}');
        print('   - Ubicación (Location): ${locationGranted ? 'CONCEDIDO' : 'DENEGADO'}');

        if (!scanGranted || !connectGranted) {
          print('❌ Permisos de Bluetooth (Scan o Connect) denegados. No se puede continuar.');
          return false;
        }
        if (!locationGranted) {
          print('❌ Permiso de Ubicación denegado. Es necesario para buscar dispositivos.');
          return false;
        }
      }
      return true;
    } catch (e) {
      print('❌ Error fatal solicitando permisos: $e');
      return false;
    }
  }

  Future<bool> isBluetoothEnabled() async {
    try {
      return await _methodChannel.invokeMethod('isBluetoothEnabled') ?? false;
    } catch (e) {
      print('❌ Error verificando Bluetooth: $e');
      return false;
    }
  }

  Future<bool> enableBluetooth() async {
    try {
      return await _methodChannel.invokeMethod('enableBluetooth') ?? false;
    } catch (e) {
      print('❌ Error habilitando Bluetooth: $e');
      return false;
    }
  }

  Future<List<BluetoothDevice>> getPairedDevices() async {
    try {
      print('📱 Obteniendo dispositivos emparejados...');
      final result = await _methodChannel.invokeMethod('getPairedDevices');

      if (result != null && result is List) {
        List<BluetoothDevice> pairedDevices = [];

        for (var deviceData in result) {
          final device = BluetoothDevice(
            name: deviceData['name'] ?? 'Dispositivo desconocido',
            address: deviceData['address'] ?? '',
            type: BluetoothDeviceType.classic, // emparejados suelen ser Classic
            isPaired: true,
          );
          pairedDevices.add(device);
          print('📱 Dispositivo emparejado: ${device.name} (${device.address})');
        }

        return pairedDevices;
      }

      return [];
    } catch (e) {
      print('❌ Error obteniendo dispositivos emparejados: $e');
      return [];
    }
  }

  // Solo escanea por el tipo indicado (o el requerido por defecto si no se pasa)
  Future<bool> startDiscovery({BluetoothDeviceType? deviceType}) async {
    try {
      final finalType = deviceType ?? _requiredType; // BLE por defecto
      print('🔍 Iniciando búsqueda de dispositivos... Tipo: ${finalType.name.toUpperCase()}');

      _discoveringController.add(true);
      _discoveredDevices.clear();
      _devicesController.add(List.from(_discoveredDevices));

      // Solo añadir emparejados cuando el modo es Classic
      if (finalType == BluetoothDeviceType.classic) {
        final pairedDevices = await getPairedDevices();
        final filteredPaired =
        (_targetDeviceName != null && _targetDeviceName!.isNotEmpty)
            ? pairedDevices
            .where((d) =>
            d.name.toLowerCase().contains(_targetDeviceName!.toLowerCase()))
            .toList()
            : pairedDevices;

        // Filtra además por tipo requerido (aunque paired ya vienen classic)
        _discoveredDevices.addAll(
          filteredPaired.where((d) => d.type == finalType),
        );
        _devicesController.add(List.from(_discoveredDevices));
      }

      final success = await _methodChannel.invokeMethod('startDiscovery', {
        'deviceType': finalType.name, // 'ble' | 'classic'
      });

      // Auto-stop tras 1s para UX consistente
      _discoveryAutoStopTimer?.cancel();
      _discoveryAutoStopTimer = Timer(const Duration(seconds: 1), () async {
        await stopDiscovery();
        // Al terminar, publica lo que haya. Si está vacío, la UI mostrará “no hay compatibles”
        _devicesController.add(List.from(_discoveredDevices));
      });

      return success ?? false;
    } catch (e) {
      print('❌ Error iniciando búsqueda: $e');
      _discoveringController.add(false);
      return false;
    }
  }

  Future<bool> stopDiscovery() async {
    try {
      _discoveryAutoStopTimer?.cancel();
      final res = await _methodChannel.invokeMethod('stopDiscovery') ?? false;
      _discoveringController.add(false);
      return res;
    } catch (e) {
      print('❌ Error deteniendo búsqueda: $e');
      _discoveringController.add(false);
      return false;
    }
  }

  // Conecta SOLO por el tipo indicado (o el requerido por defecto si no se pasa)
  Future<bool> connectToDevice(BluetoothDevice device, {BluetoothDeviceType? forcedType}) async {
    try {
      final finalType = forcedType ?? _requiredType; // BLE por defecto
      print('🔗 Conectando a ${device.name} (${device.address}) via ${finalType.name.toUpperCase()}...');

      // Cancelar intento previo
      _connectTimer?.cancel();
      if (_connectCompleter != null && !_connectCompleter!.isCompleted) {
        _connectCompleter!.complete(false);
      }
      _connectCompleter = Completer<bool>();

      _updateConnectionState(BluetoothConnectionState.connecting);

      bool isTargetDevice = false;
      if (_targetDeviceName != null && _targetDeviceName!.isNotEmpty) {
        isTargetDevice =
            device.name.toLowerCase().contains(_targetDeviceName!.toLowerCase());
        print('🎯 Dispositivo objetivo: ${isTargetDevice ? 'SÍ' : 'NO'} '
            '(buscando: $_targetDeviceName en: ${device.name})');
      }

      // Timeout 5s
      _connectTimer = Timer(const Duration(seconds: 2), () {
        if (_currentState == BluetoothConnectionState.connecting) {
          print('⏱️ Timeout de conexión alcanzado (2s)');
          _methodChannel.invokeMethod('cancelConnection');
          _updateConnectionState(BluetoothConnectionState.error);
          if (_connectCompleter != null && !_connectCompleter!.isCompleted) {
            _connectCompleter!.complete(false);
          }
        }
      });

      final started = await _connectWithType(device, finalType, isTargetDevice);

      if (started != true) {
        print('❌ No se pudo iniciar la conexión');
        _connectTimer?.cancel();
        _updateConnectionState(BluetoothConnectionState.error);
        return false;
      }

      // Espera a resultado o timeout
      final result = await _connectCompleter!.future;
      if (result) {
        _connectedDevice = device;
        print('✅ Conectado a ${device.name}');
        // Pequeña espera y manda PING
        await Future.delayed(const Duration(milliseconds: 300));
        await sendCommand(ComandosBluetooth.TEST_CONEXION);
      }
      return result;
    } catch (e) {
      print('❌ Error conectando: $e');
      _connectTimer?.cancel();
      if (_connectCompleter != null && !_connectCompleter!.isCompleted) {
        _connectCompleter!.complete(false);
      }
      _updateConnectionState(BluetoothConnectionState.error);
      return false;
    }
  }

  Future<bool> _connectWithType(
      BluetoothDevice device, BluetoothDeviceType type, bool isTargetDevice) async {
    try {
      final success = await _methodChannel.invokeMethod('connectToDevice', {
        'address': device.address,
        'type': type.name, // 'ble' | 'classic'
        'targetDeviceName': isTargetDevice ? _targetDeviceName : null,
      });

      return success ?? false;
    } catch (e) {
      print('❌ Error conectando con tipo $type: $e');
      return false;
    }
  }

  Future<bool> disconnect() async {
    try {
      print('🔌 Desconectando...');
      final success = await _methodChannel.invokeMethod('disconnect');

      if (success == true) {
        _connectedDevice = null;
        _updateConnectionState(BluetoothConnectionState.disconnected);
        print('✅ Desconectado');
      }

      return success ?? false;
    } catch (e) {
      print('❌ Error desconectando: $e');
      return false;
    }
  }

  Future<bool> sendCommand(String command) async {
    if (!isConnected) {
      print('❌ No hay dispositivo conectado');
      return false;
    }

    try {
      print('📤 Enviando comando: $command');

      String commandToSend = command;
      if (_connectedDevice?.isHcModule == true && !command.endsWith('\n')) {
        commandToSend = '$command\n';
      }

      final success = await _methodChannel.invokeMethod('sendData', {
        'data': commandToSend,
      });

      if (success == true) {
        print('✅ Comando enviado: $commandToSend');
      } else {
        print('❌ Error enviando comando: $commandToSend');
      }

      return success ?? false;
    } catch (e) {
      print('❌ Error enviando comando $command: $e');
      return false;
    }
  }

  Future<bool> controlarLED(int numeroLed, bool encender) async {
    if (numeroLed == 1) {
      return await sendCommand(
          encender ? ComandosBluetooth.LED_ENCENDER : ComandosBluetooth.LED_APAGAR);
    } else {
      return await sendCommand(ComandosBluetooth.ledComando(numeroLed, encender));
    }
  }

  Future<bool> encenderTodosLEDs() async => await sendCommand("ALLON");
  Future<bool> apagarTodosLEDs() async => await sendCommand("ALLOFF");

  Future<bool> reproducirMusica() async => await sendCommand(ComandosBluetooth.MUSICA_PLAY);
  Future<bool> pausarMusica() async => await sendCommand(ComandosBluetooth.MUSICA_PAUSE);
  Future<bool> detenerMusica() async => await sendCommand(ComandosBluetooth.MUSICA_STOP);
  Future<bool> siguienteCancion() async => await sendCommand(ComandosBluetooth.MUSICA_NEXT);
  Future<bool> cancionAnterior() async => await sendCommand(ComandosBluetooth.MUSICA_PREV);
  Future<bool> reproducirCancionEspecifica(int numeroCancion) async =>
      await sendCommand(ComandosBluetooth.reproducirCancion(numeroCancion));

  Future<bool> controlarHumo(bool encender) async =>
      await sendCommand(encender ? ComandosBluetooth.HUMO_ENCENDER : ComandosBluetooth.HUMO_APAGAR);

  Future<bool> obtenerEstado() async => await sendCommand(ComandosBluetooth.OBTENER_ESTADO);

  Future<void> _handleMethodCall(MethodCall call) async {
    switch (call.method) {
      case 'onDeviceFound':
        _handleDeviceFound(call.arguments);
        break;
      case 'onConnectionStateChanged':
        _handleConnectionStateChanged(call.arguments);
        break;
      case 'onDataReceived':
        _handleDataReceived(call.arguments);
        break;
    }
  }

  void _handleDeviceFound(dynamic arguments) {
    try {
      final Map<String, dynamic> deviceData = Map<String, dynamic>.from(arguments);

      final typeStr = (deviceData['type'] as String?)?.toLowerCase();
      final devType = typeStr == 'ble'
          ? BluetoothDeviceType.ble
          : BluetoothDeviceType.classic;

      final device = BluetoothDevice(
        name: deviceData['name'] ?? 'Dispositivo desconocido',
        address: deviceData['address'] ?? '',
        type: devType,
        rssi: deviceData['rssi'],
        isPaired: deviceData['isPaired'] ?? false,
      );

      // Filtrar por tipo requerido
      if (device.type != _requiredType) {
        // Evita mezclar pilas si el nativo reporta de ambas
        return;
      }

      // Evitar duplicados por dirección
      if (_discoveredDevices.any((d) => d.address == device.address)) {
        return;
      }

      // Filtrado por nombre objetivo
      if (_targetDeviceName != null && _targetDeviceName!.isNotEmpty) {
        final lowerTarget = _targetDeviceName!.toLowerCase();
        final lowerName = (device.name).toLowerCase();
        if (!lowerName.contains(lowerTarget)) {
          print('📱 Dispositivo ignorado por filtro: ${device.name}');
          return;
        }
      }

      _discoveredDevices.add(device);
      _devicesController.add(List.from(_discoveredDevices));

      final isTarget = (_targetDeviceName != null &&
          _targetDeviceName!.isNotEmpty &&
          device.name.toLowerCase().contains(_targetDeviceName!.toLowerCase()));

      print('📱 Dispositivo encontrado: ${device.name} ${isTarget ? '(COMPATIBLE)' : ''}');
    } catch (e) {
      print('❌ Error procesando dispositivo encontrado: $e');
    }
  }

  void _handleConnectionStateChanged(dynamic arguments) {
    try {
      final String state = arguments as String;
      BluetoothConnectionState newState;

      switch (state) {
        case 'connected':
          newState = BluetoothConnectionState.connected;
          _connectTimer?.cancel();
          if (_connectCompleter != null && !_connectCompleter!.isCompleted) {
            _connectCompleter!.complete(true);
          }
          break;
        case 'connecting':
          newState = BluetoothConnectionState.connecting;
          break;
        case 'disconnected':
          newState = BluetoothConnectionState.disconnected;
          _connectedDevice = null;
          _connectTimer?.cancel();
          if (_connectCompleter != null && !_connectCompleter!.isCompleted) {
            _connectCompleter!.complete(false);
          }
          break;
        default:
          newState = BluetoothConnectionState.error;
          _connectTimer?.cancel();
          if (_connectCompleter != null && !_connectCompleter!.isCompleted) {
            _connectCompleter!.complete(false);
          }
      }

      _updateConnectionState(newState);
    } catch (e) {
      print('❌ Error procesando cambio de estado: $e');
    }
  }

  void _handleDataReceived(dynamic arguments) {
    try {
      final String data = arguments as String;
      print('📥 Datos recibidos: $data');
      _dataController.add(data);
    } catch (e) {
      print('❌ Error procesando datos recibidos: $e');
    }
  }

  void _updateConnectionState(BluetoothConnectionState newState) {
    if (_currentState != newState) {
      _currentState = newState;
      _connectionStateController.add(newState);
      print('🔄 Estado de conexión cambiado a: $newState');
    }
  }

  void dispose() {
    _connectionStateController.close();
    _devicesController.close();
    _dataController.close();
    _discoveringController.close();
    _connectTimer?.cancel();
    _discoveryAutoStopTimer?.cancel();
  }
}