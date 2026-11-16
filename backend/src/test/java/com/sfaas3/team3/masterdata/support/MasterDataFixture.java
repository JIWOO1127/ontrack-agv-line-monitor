package com.sfaas3.team3.masterdata.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;
import java.util.stream.Stream;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 시험용 기준정보 폴더. 저장소의 실제 JSON(docs/design/master-data/)을 임시 폴더로 복사한 뒤 일부만 고친다.
 * 원본 파일은 바꾸지 않는다.
 */
public final class MasterDataFixture {

    /** Gradle 테스트의 작업 폴더는 backend/ 이다. */
    public static final Path REAL_DIR = Path.of("../docs/design/master-data");

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private final Path dir;

    private MasterDataFixture(Path dir) {
        this.dir = dir;
    }

    /** 실제 기준정보 16개 파일을 tempDir에 복사한다. */
    public static MasterDataFixture copyOfReal(Path tempDir) {
        try (Stream<Path> files = Files.list(REAL_DIR)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".json")).toList()) {
                Files.copy(f, tempDir.resolve(f.getFileName()));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new MasterDataFixture(tempDir);
    }

    public Path dir() {
        return dir;
    }

    public void delete(String file) {
        try {
            Files.delete(dir.resolve(file));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public void writeRaw(String file, String text) {
        try {
            Files.writeString(dir.resolve(file), text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 파일 전체({sheet, columns, rows})를 고친다. */
    public void edit(String file, Consumer<ObjectNode> change) {
        try {
            ObjectNode body = (ObjectNode) MAPPER.readTree(Files.readString(dir.resolve(file)));
            change.accept(body);
            Files.writeString(dir.resolve(file), MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(body));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** rows[index](0부터)를 고친다. 오류 메시지의 행 번호는 index + 1 이다. */
    public void editRow(String file, int index, Consumer<ObjectNode> change) {
        edit(file, body -> change.accept((ObjectNode) body.get("rows").get(index)));
    }

    /** rows[index]를 복사해 맨 뒤에 더한다(같은 키의 행이 하나 더 생긴다). */
    public void duplicateRow(String file, int index) {
        edit(file, body -> {
            ArrayNode rows = (ArrayNode) body.get("rows");
            rows.add(rows.get(index).deepCopy());
        });
    }
}
