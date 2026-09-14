package org.dlog.client.code.api;

import java.util.function.Function;

public interface HasDLogActionName {
  Function<Object, String> DEFAULT_ACTION_NAME_BUILDER =
      delegate -> {
        if (delegate instanceof HasDLogActionName) {
          return ((HasDLogActionName) delegate).getDLogActionName();
        }

        return delegate.getClass().getSimpleName() + "@" + delegate.hashCode();
      };

  String getDLogActionName();
}
