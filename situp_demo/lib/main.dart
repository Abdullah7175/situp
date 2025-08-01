import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:permission_handler/permission_handler.dart';
import 'package:camera/camera.dart';
import 'dart:convert';
import 'dart:async';

void main() {
  runApp(SitupApp());
}

enum FlowMode { auto, manual }

class SitupApp extends StatelessWidget {
  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'Sit-up Counter',
      theme: ThemeData(primarySwatch: Colors.blue),
      home: LoadingScreen(),
    );
  }
}

class LoadingScreen extends StatefulWidget {
  @override
  State<LoadingScreen> createState() => _LoadingScreenState();
}

class _LoadingScreenState extends State<LoadingScreen> {
  bool _ready = false;

  @override
  void initState() {
    super.initState();
    _init();
  }

  Future<void> _init() async {
    await Future.delayed(Duration(seconds: 2)); // Simulate loading
    setState(() {
      _ready = true;
    });
  }

  @override
  Widget build(BuildContext context) {
    if (_ready) {
      return SetupScreen();
    }
    return Scaffold(
      backgroundColor: Colors.blue[50],
      body: Center(
        child: Column(
          mainAxisAlignment: MainAxisAlignment.center,
          children: [
            CircularProgressIndicator(),
            SizedBox(height: 24),
            Text('Sit-up Counter', style: TextStyle(fontSize: 28, fontWeight: FontWeight.bold, color: Colors.blue)),
            SizedBox(height: 8),
            Text('Loading...', style: TextStyle(fontSize: 16, color: Colors.blueGrey)),
          ],
        ),
      ),
    );
  }
}

class SetupScreen extends StatefulWidget {
  @override
  State<SetupScreen> createState() => _SetupScreenState();
}

class _SetupScreenState extends State<SetupScreen> {
  int _timer = 60;
  FlowMode _mode = FlowMode.manual;
  final _formKey = GlobalKey<FormState>();

  Future<void> _setPluginMode(FlowMode mode) async {
    const platform = MethodChannel('situp_plugin');
    await platform.invokeMethod('setMode', {'mode': mode == FlowMode.auto ? 'auto' : 'manual'});
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      backgroundColor: Colors.white,
      body: SafeArea(
        child: Center(
          child: Padding(
            padding: const EdgeInsets.all(24.0),
            child: Form(
              key: _formKey,
              child: Column(
                mainAxisAlignment: MainAxisAlignment.center,
                children: [
                  Text('Sit-up Counter', style: TextStyle(fontSize: 32, fontWeight: FontWeight.bold, color: Colors.blue)),
                  SizedBox(height: 32),
                  TextFormField(
                    initialValue: '60',
                    keyboardType: TextInputType.number,
                    decoration: InputDecoration(
                      labelText: 'Timer (seconds)',
                      border: OutlineInputBorder(),
                    ),
                    validator: (value) {
                      if (value == null || value.isEmpty) return 'Enter timer';
                      final n = int.tryParse(value);
                      if (n == null || n < 10) return 'Enter at least 10 seconds';
                      return null;
                    },
                    onSaved: (value) {
                      _timer = int.tryParse(value ?? '60') ?? 60;
                    },
                  ),
                  SizedBox(height: 24),
                  Row(
                    mainAxisAlignment: MainAxisAlignment.center,
                    children: [
                      ChoiceChip(
                        label: Text('Manual'),
                        selected: _mode == FlowMode.manual,
                        onSelected: (v) async {
                          setState(() => _mode = FlowMode.manual);
                          await _setPluginMode(FlowMode.manual);
                        },
                      ),
                      SizedBox(width: 16),
                      ChoiceChip(
                        label: Text('Auto Flow'),
                        selected: _mode == FlowMode.auto,
                        onSelected: (v) async {
                          setState(() => _mode = FlowMode.auto);
                          await _setPluginMode(FlowMode.auto);
                        },
                      ),
                    ],
                  ),
                  SizedBox(height: 32),
                  ElevatedButton(
                    onPressed: () async {
                      if (_formKey.currentState?.validate() ?? false) {
                        _formKey.currentState?.save();
                        await _setPluginMode(_mode);
                        Navigator.of(context).pushReplacement(
                          MaterialPageRoute(
                            builder: (_) => SitupScreen(
                              timer: _timer,
                              mode: _mode,
                            ),
                          ),
                        );
                      }
                    },
                    style: ElevatedButton.styleFrom(
                      backgroundColor: Colors.blue,
                      foregroundColor: Colors.white,
                      padding: EdgeInsets.symmetric(vertical: 16, horizontal: 32),
                      textStyle: TextStyle(fontSize: 18, fontWeight: FontWeight.bold),
                    ),
                    child: Text('Start'),
                  ),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }
}

class SitupScreen extends StatefulWidget {
  final int timer;
  final FlowMode mode;
  const SitupScreen({Key? key, required this.timer, required this.mode}) : super(key: key);
  @override
  State<SitupScreen> createState() => _SitupScreenState();
}

class _SitupScreenState extends State<SitupScreen> {
  static const platform = MethodChannel('situp_plugin');
  static const eventChannel = EventChannel('situp_plugin_stream');

  String pose = 'Idle';
  String error = '';
  int count = 0;
  bool isDetectionRunning = false;
  bool isRecording = false;
  bool isCountdownActive = false;
  int countdownSeconds = 60;
  int currentCountdown = 60;
  Timer? countdownTimer;
  CameraController? _cameraController;
  List<CameraDescription>? _cameras;
  bool _cameraInitialized = false;
  int _currentCameraIndex = 0;
  late FlowMode _mode;
  bool _autoFlowActive = false;

  @override
  void initState() {
    super.initState();
    countdownSeconds = widget.timer;
    currentCountdown = widget.timer;
    _mode = widget.mode;
    _listenUpdates();
    _requestPermissions();
    _initCamera();
  }

  Future<void> _initCamera() async {
    _cameras = await availableCameras();
    if (_cameras != null && _cameras!.isNotEmpty) {
      _cameraController = CameraController(_cameras![_currentCameraIndex], ResolutionPreset.medium);
      await _cameraController!.initialize();
      setState(() {
        _cameraInitialized = true;
      });
      await _cameraController!.startImageStream((CameraImage image) {
        _sendFrameToNative(image);
      });
    }
  }

  void _sendFrameToNative(CameraImage image) async {
    try {
      final bytes = image.planes[0].bytes;
      await platform.invokeMethod('processFrame', {
        'data': base64Encode(bytes),
        'width': image.width,
        'height': image.height,
        'format': image.format.group.toString(),
      });
    } catch (e) {
      print('Failed to send frame: $e');
    }
  }

  @override
  void dispose() {
    _cameraController?.dispose();
    countdownTimer?.cancel();
    super.dispose();
  }

  void _listenUpdates() {
    eventChannel.receiveBroadcastStream().listen((event) {
      final data = Map<String, dynamic>.from(event);
      setState(() {
        pose = data['pose'] ?? 'N/A';
        error = data['error'] ?? '';
        count = data['count'] ?? 0;
      });
    });
  }

  void _requestPermissions() async {
    await Permission.camera.request();
  }

  void _startDetection() async {
    await platform.invokeMethod('startDetection');
    if (_mode == FlowMode.manual) {
      await platform.invokeMethod('playStartSound');
    }
    setState(() {
      isDetectionRunning = true;
    });
  }

  void _stopDetection() async {
    await platform.invokeMethod('stopDetection');
    setState(() {
      isDetectionRunning = false;
    });
  }

  void _startCountdown() async {
    setState(() {
      isCountdownActive = true;
      currentCountdown = countdownSeconds;
    });
    // Do NOT play start sound here
    countdownTimer = Timer.periodic(Duration(seconds: 1), (timer) {
      setState(() {
        currentCountdown--;
      });
      if (currentCountdown <= 0) {
        timer.cancel();
        _stopCountdown();
      }
    });
    await _startVideoRecording();
  }

  void _stopCountdown() async {
    countdownTimer?.cancel();
    await _stopVideoRecording();
    await platform.invokeMethod('playTimeOverSound');
    setState(() {
      isCountdownActive = false;
      isRecording = false;
    });
  }

  Future<void> _switchCamera() async {
    if (_cameras == null || _cameras!.isEmpty) return;
    await _cameraController?.dispose();
    _currentCameraIndex = (_currentCameraIndex + 1) % _cameras!.length;
    _cameraController = CameraController(_cameras![_currentCameraIndex], ResolutionPreset.medium);
    await _cameraController!.initialize();
    await _cameraController!.startImageStream((CameraImage image) {
      _sendFrameToNative(image);
    });
    await platform.invokeMethod('switchCamera');
    setState(() {
      _cameraInitialized = true;
    });
  }

  Future<void> _startVideoRecording() async {
    await platform.invokeMethod('startVideoRecording');
    setState(() {
      isRecording = true;
    });
  }

  Future<void> _stopVideoRecording() async {
    await platform.invokeMethod('stopVideoRecording');
    setState(() {
      isRecording = false;
    });
  }

  String _formatTime(int seconds) {
    int minutes = seconds ~/ 60;
    int remainingSeconds = seconds % 60;
    return '${minutes.toString().padLeft(2, '0')}:${remainingSeconds.toString().padLeft(2, '0')}';
  }

  void _toggleAutoFlow() async {
    setState(() {
      _autoFlowActive = !_autoFlowActive;
      _mode = _autoFlowActive ? FlowMode.auto : FlowMode.manual;
    });
    await platform.invokeMethod('setMode', {'mode': _mode == FlowMode.auto ? 'auto' : 'manual'});
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        title: Text('Sit-up Counter'),
        backgroundColor: Colors.blue,
        foregroundColor: Colors.white,
        actions: [
          IconButton(
            icon: Icon(Icons.home),
            onPressed: () {
              Navigator.of(context).pushAndRemoveUntil(
                MaterialPageRoute(builder: (_) => SetupScreen()),
                (route) => false,
              );
            },
          ),
        ],
      ),
      body: SafeArea(
        child: SingleChildScrollView(
          padding: EdgeInsets.all(16.0),
          child: Column(
            children: <Widget>[
              // Camera preview section
              Container(
                width: double.infinity,
                height: 300,
                decoration: BoxDecoration(
                  border: Border.all(color: Colors.grey),
                  borderRadius: BorderRadius.circular(8),
                ),
                child: ClipRRect(
                  borderRadius: BorderRadius.circular(8),
                  child: _cameraInitialized && _cameraController != null
                      ? CameraPreview(_cameraController!)
                      : Container(
                          color: Colors.black12,
                          child: Center(
                            child: Column(
                              mainAxisAlignment: MainAxisAlignment.center,
                              children: [
                                Icon(Icons.camera_alt, size: 48, color: Colors.grey),
                                SizedBox(height: 8),
                                Text('Camera loading...', style: TextStyle(color: Colors.grey)),
                              ],
                            ),
                          ),
                        ),
                ),
              ),
              SizedBox(height: 20),
              if (isCountdownActive)
                Container(
                  padding: EdgeInsets.all(16),
                  decoration: BoxDecoration(
                    color: Colors.orange[100],
                    borderRadius: BorderRadius.circular(8),
                    border: Border.all(color: Colors.orange),
                  ),
                  child: Row(
                    mainAxisAlignment: MainAxisAlignment.center,
                    children: [
                      Icon(Icons.timer, color: Colors.orange),
                      SizedBox(width: 8),
                      Text(
                        'Time Remaining: ${_formatTime(currentCountdown)}',
                        style: TextStyle(
                          fontSize: 18,
                          fontWeight: FontWeight.bold,
                          color: Colors.orange[800],
                        ),
                      ),
                    ],
                  ),
                ),
              SizedBox(height: 20),
              Container(
                padding: EdgeInsets.all(16),
                decoration: BoxDecoration(
                  color: Colors.grey[100],
                  borderRadius: BorderRadius.circular(8),
                ),
                child: Column(
                  children: [
                    Row(
                      mainAxisAlignment: MainAxisAlignment.spaceBetween,
                      children: [
                        Text('Pose:', style: TextStyle(fontWeight: FontWeight.bold)),
                        Text(pose, style: TextStyle(color: Colors.blue)),
                      ],
                    ),
                    SizedBox(height: 8),
                    Row(
                      mainAxisAlignment: MainAxisAlignment.spaceBetween,
                      children: [
                        Text('Count:', style: TextStyle(fontWeight: FontWeight.bold)),
                        Text('$count', style: TextStyle(color: Colors.green, fontSize: 18, fontWeight: FontWeight.bold)),
                      ],
                    ),
                    if (error.isNotEmpty) ...[
                      SizedBox(height: 8),
                      Row(
                        mainAxisAlignment: MainAxisAlignment.spaceBetween,
                        children: [
                          Text('Error:', style: TextStyle(fontWeight: FontWeight.bold)),
                          Expanded(
                            child: Text(error, 
                              style: TextStyle(color: Colors.red),
                              textAlign: TextAlign.end,
                            ),
                          ),
                        ],
                      ),
                    ],
                  ],
                ),
              ),
              SizedBox(height: 20),
              Column(
                children: [
                  Row(
                    children: [
                      Expanded(
                        child: ElevatedButton(
                          onPressed: isDetectionRunning ? null : _startDetection,
                          style: ElevatedButton.styleFrom(
                            backgroundColor: Colors.green,
                            foregroundColor: Colors.white,
                            padding: EdgeInsets.symmetric(vertical: 12),
                          ),
                          child: Text('Start Detection'),
                        ),
                      ),
                      SizedBox(width: 12),
                      Expanded(
                        child: ElevatedButton(
                          onPressed: !isDetectionRunning ? null : _stopDetection,
                          style: ElevatedButton.styleFrom(
                            backgroundColor: Colors.red,
                            foregroundColor: Colors.white,
                            padding: EdgeInsets.symmetric(vertical: 12),
                          ),
                          child: Text('Stop Detection'),
                        ),
                      ),
                    ],
                  ),
                  SizedBox(height: 12),
                  Row(
                    children: [
                      Expanded(
                        child: ElevatedButton(
                          onPressed: isCountdownActive ? null : _startCountdown,
                          style: ElevatedButton.styleFrom(
                            backgroundColor: Colors.purple,
                            foregroundColor: Colors.white,
                            padding: EdgeInsets.symmetric(vertical: 12),
                          ),
                          child: Text('Start Countdown'),
                        ),
                      ),
                      SizedBox(width: 12),
                      Expanded(
                        child: ElevatedButton(
                          onPressed: !isCountdownActive ? null : _stopCountdown,
                          style: ElevatedButton.styleFrom(
                            backgroundColor: Colors.orange,
                            foregroundColor: Colors.white,
                            padding: EdgeInsets.symmetric(vertical: 12),
                          ),
                          child: Text('Stop Countdown'),
                        ),
                      ),
                    ],
                  ),
                  SizedBox(height: 12),
                  Row(
                    children: [
                      Expanded(
                        child: ElevatedButton(
                          onPressed: _switchCamera,
                          style: ElevatedButton.styleFrom(
                            backgroundColor: Colors.blue,
                            foregroundColor: Colors.white,
                            padding: EdgeInsets.symmetric(vertical: 12),
                          ),
                          child: Text('Switch Camera'),
                        ),
                      ),
                      SizedBox(width: 12),
                      Expanded(
                        child: ElevatedButton(
                          onPressed: isRecording ? null : _startVideoRecording,
                          style: ElevatedButton.styleFrom(
                            backgroundColor: Colors.red,
                            foregroundColor: Colors.white,
                            padding: EdgeInsets.symmetric(vertical: 12),
                          ),
                          child: Text('Start Recording'),
                        ),
                      ),
                    ],
                  ),
                  SizedBox(height: 12),
                  SizedBox(
                    width: double.infinity,
                    child: ElevatedButton(
                      onPressed: !isRecording ? null : _stopVideoRecording,
                      style: ElevatedButton.styleFrom(
                        backgroundColor: Colors.grey,
                        foregroundColor: Colors.white,
                        padding: EdgeInsets.symmetric(vertical: 12),
                      ),
                      child: Text('Stop Recording'),
                    ),
                  ),
                  SizedBox(height: 12),
                  // Auto/manual flow toggle
                  SizedBox(
                    width: double.infinity,
                    child: OutlinedButton.icon(
                      icon: Icon(_autoFlowActive ? Icons.pause_circle : Icons.play_circle, color: Colors.blue),
                      label: Text(_autoFlowActive ? 'Stop Auto Flow' : 'Start Auto Flow', style: TextStyle(color: Colors.blue)),
                      onPressed: _toggleAutoFlow,
                      style: OutlinedButton.styleFrom(
                        side: BorderSide(color: Colors.blue),
                        padding: EdgeInsets.symmetric(vertical: 14),
                      ),
                    ),
                  ),
                ],
              ),
              SizedBox(height: 20),
            ],
          ),
        ),
      ),
    );
  }
}
