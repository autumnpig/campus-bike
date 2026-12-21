package cn.campusbike.http;

import java.util.List;

public record PageResult<T>(int page, int size, long total, List<T> items) {
  public PageResult {
    items = List.copyOf(items);
  }

  public static <T> PageResult<T> of(PageRequest request, long total, List<T> items) {
    return new PageResult<>(request.page(), request.size(), total, items);
  }
}
