package cn.campusbike.http;

import java.util.Set;
import java.util.regex.Pattern;

public final class PageRequest {
  private static final int DEFAULT_PAGE = 1;
  private static final int DEFAULT_SIZE = 20;
  private static final int MAX_SIZE = 100;
  private static final Pattern INTEGER = Pattern.compile("[0-9]+");
  private static final Pattern SORT = Pattern.compile("([a-zA-Z0-9_]+),(asc|desc)");

  private final int page;
  private final int size;
  private final Sort sort;

  private PageRequest(int page, int size, Sort sort) {
    this.page = page;
    this.size = size;
    this.sort = sort;
  }

  public static PageRequest parse(
      String page, String size, String sort, Set<String> allowedFields) {
    int pageNumber = parseNumber(page, DEFAULT_PAGE, Integer.MAX_VALUE, "page");
    int pageSize = parseNumber(size, DEFAULT_SIZE, MAX_SIZE, "size");
    return new PageRequest(pageNumber, pageSize, parseSort(sort, allowedFields));
  }

  public int page() {
    return page;
  }

  public int size() {
    return size;
  }

  public Sort sort() {
    return sort;
  }

  public long offset() {
    return (page - 1L) * size;
  }

  private static int parseNumber(String value, int defaultValue, int maxValue, String field) {
    if (value == null) {
      return defaultValue;
    }
    if (INTEGER.matcher(value).matches()) {
      try {
        int number = Integer.parseInt(value);
        if (number >= 1 && number <= maxValue) {
          return number;
        }
      } catch (NumberFormatException failure) {
        throw invalidNumber(field, maxValue);
      }
    }
    throw invalidNumber(field, maxValue);
  }

  private static ApiException invalidNumber(String field, int maxValue) {
    return new ApiException(ErrorCode.INVALID_ARGUMENT, field + " 必须为 1 到 " + maxValue + " 的整数");
  }

  private static Sort parseSort(String value, Set<String> allowedFields) {
    if (value == null) {
      return null;
    }
    var matcher = SORT.matcher(value);
    if (!matcher.matches()) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "sort 必须使用字段名,asc 或字段名,desc");
    }
    String field = matcher.group(1);
    if (!field.equals("id") && !allowedFields.contains(field)) {
      throw new ApiException(ErrorCode.INVALID_ARGUMENT, "sort 使用了不支持的排序字段");
    }
    return new Sort(field, matcher.group(2).equals("asc") ? Direction.ASC : Direction.DESC);
  }

  public record Sort(String field, Direction direction) {}

  public enum Direction {
    ASC,
    DESC
  }
}
