
import 'situp_plugin_platform_interface.dart';

class SitupPlugin {
  Future<String?> getPlatformVersion() {
    return SitupPluginPlatform.instance.getPlatformVersion();
  }
}
