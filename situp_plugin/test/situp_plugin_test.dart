import 'package:flutter_test/flutter_test.dart';
import 'package:situp_plugin/situp_plugin.dart';
import 'package:situp_plugin/situp_plugin_platform_interface.dart';
import 'package:situp_plugin/situp_plugin_method_channel.dart';
import 'package:plugin_platform_interface/plugin_platform_interface.dart';

class MockSitupPluginPlatform
    with MockPlatformInterfaceMixin
    implements SitupPluginPlatform {

  @override
  Future<String?> getPlatformVersion() => Future.value('42');
}

void main() {
  final SitupPluginPlatform initialPlatform = SitupPluginPlatform.instance;

  test('$MethodChannelSitupPlugin is the default instance', () {
    expect(initialPlatform, isInstanceOf<MethodChannelSitupPlugin>());
  });

  test('getPlatformVersion', () async {
    SitupPlugin situpPlugin = SitupPlugin();
    MockSitupPluginPlatform fakePlatform = MockSitupPluginPlatform();
    SitupPluginPlatform.instance = fakePlatform;

    expect(await situpPlugin.getPlatformVersion(), '42');
  });
}
