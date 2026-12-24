package org.dlog.webapp.inbound.via_own_server.impl;

import com.google.common.base.Preconditions;
import com.google.gson.Gson;
import java.io.File;
import java.nio.charset.StandardCharsets;
import org.apache.commons.io.FileUtils;
import org.dlog.webapp.inbound.via_own_server.DLogNettyServerConfigLoader;
import org.dlog.webapp.inbound.via_own_server.dto.DLogNettyServerBindingConfigDto;
import org.dlog.webapp.inbound.via_own_server.dto.DLogNettyServerConfigDto;

public class DLogNettyServerConfigLoaderFileImpl implements DLogNettyServerConfigLoader {
  private final File file;
  private final Gson gson;

  public DLogNettyServerConfigLoaderFileImpl(File file) {
    Preconditions.checkNotNull(file, "File required");
    this.file = file;
    this.gson = new Gson();
  }

  @Override
  public DLogNettyServerConfigDto load() {
    try {
      if (!file.exists()) {
        return buildDefaultConfig();
      }
      String str = FileUtils.readFileToString(file, StandardCharsets.UTF_8);
      return gson.fromJson(str, DLogNettyServerConfigDto.class);
    } catch (Exception e) {
      throw new RuntimeException("Failed to load config from " + file.getAbsolutePath(), e);
    }
  }

  public static DLogNettyServerConfigDto buildDefaultConfig() {
    DLogNettyServerConfigDto defaultConfig = new DLogNettyServerConfigDto();
    DLogNettyServerBindingConfigDto defaultServerBindingConfig =
        new DLogNettyServerBindingConfigDto();
    defaultServerBindingConfig.setPort(4223);
    defaultConfig.setServerBindingConfig(defaultServerBindingConfig);
    return defaultConfig;
  }
}
