package cn.campusbike.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class HttpContractTest {
  @Test
  void exposesAllResultCodesWithTheirContractStatuses() {
    Map<Integer, Set<Integer>> statusesByCode =
        Arrays.stream(ErrorCode.values())
            .collect(Collectors.toMap(ErrorCode::code, ErrorCode::httpStatuses));
    assertThat(statusesByCode)
        .containsEntry(0, Set.of(200, 201, 202))
        .containsEntry(1001, Set.of(400))
        .containsEntry(1002, Set.of(401))
        .containsEntry(1003, Set.of(403))
        .containsEntry(1004, Set.of(404))
        .containsEntry(1005, Set.of(429))
        .containsEntry(5001, Set.of(503))
        .containsEntry(5002, Set.of(503))
        .containsEntry(5003, Set.of(500))
        .hasSize(20);
    Stream.of(
            IntStream.rangeClosed(2001, 2004),
            IntStream.rangeClosed(3001, 3005),
            IntStream.rangeClosed(4001, 4002))
        .flatMapToInt(range -> range)
        .forEach(code -> assertThat(statusesByCode).containsEntry(code, Set.of(409)));
  }

  @Test
  void defaultsPaginationAndAllowsOnlyWhitelistedSorts() {
    var defaults = PageRequest.parse(null, null, null, Set.of());
    assertThat(defaults.page()).isEqualTo(1);
    assertThat(defaults.size()).isEqualTo(20);
    assertThat(defaults.sort()).isNull();
    assertThat(PageResult.of(defaults, 0, List.of()))
        .isEqualTo(new PageResult<>(1, 20, 0, List.of()));

    var lastPage = PageRequest.parse("2147483647", "100", "createdAt,desc", Set.of("createdAt"));
    assertThat(lastPage.offset()).isEqualTo(214748364600L);
    assertThat(lastPage.sort())
        .isEqualTo(new PageRequest.Sort("createdAt", PageRequest.Direction.DESC));
    assertThat(PageRequest.parse("1", "1", "id,asc", Set.of()).sort().field()).isEqualTo("id");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "0", "-1", "1.5", " 1", "2147483648"})
  void rejectsInvalidPageNumbers(String page) {
    assertInvalid(() -> PageRequest.parse(page, null, null, Set.of()));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "0", "-1", "101", "1.5"})
  void rejectsInvalidPageSizes(String size) {
    assertInvalid(() -> PageRequest.parse(null, size, null, Set.of()));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "secret,asc", "id", "id,ASC", "id, asc", "id,desc,id,asc", "a-b,asc"})
  void rejectsInvalidSorts(String sort) {
    assertInvalid(() -> PageRequest.parse(null, null, sort, Set.of("a-b")));
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(
      strings = {
        "6",
        "W/\"6\"",
        "\"\"",
        "\"-1\"",
        "\"6\",\"7\"",
        "*",
        " \"6\"",
        "\"9223372036854775808\""
      })
  void rejectsInvalidIfMatch(String header) {
    assertInvalid(() -> IfMatchHeader.parse(header));
  }

  @Test
  void comparesQuotedVersionAndReturnsCurrentVersionOnConflict() {
    assertThat(IfMatchHeader.parse("\"0\"")).isZero();
    long submitted = IfMatchHeader.parse("\"006\"");
    IfMatchHeader.requireCurrent(submitted, 6);
    assertThatExceptionOfType(ApiException.class)
        .isThrownBy(() -> IfMatchHeader.requireCurrent(submitted, 7))
        .satisfies(
            failure -> {
              assertThat(failure.code()).isEqualTo(2001);
              assertThat(failure.httpStatus()).isEqualTo(409);
              assertThat(failure.data()).isEqualTo(Map.of("currentVersion", 7L));
            });
  }

  private static void assertInvalid(Runnable action) {
    assertThatExceptionOfType(ApiException.class)
        .isThrownBy(action::run)
        .satisfies(
            failure -> {
              assertThat(failure.code()).isEqualTo(1001);
              assertThat(failure.httpStatus()).isEqualTo(400);
            });
  }
}
