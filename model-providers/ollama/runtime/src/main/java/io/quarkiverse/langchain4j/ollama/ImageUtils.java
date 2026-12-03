package io.quarkiverse.langchain4j.ollama;

import java.util.List;
import java.util.stream.Collectors;

import dev.langchain4j.data.image.Image;
import dev.langchain4j.data.message.ImageContent;
import dev.langchain4j.exception.UnsupportedFeatureException;

final class ImageUtils {

    private ImageUtils() {
    }

    static final String IMAGE_URL_NOT_SUPPORTED = "Ollama does not support images given by URL; it needs the image content."
            + " Create the content from a file or from its bytes, for example ImageContent.from(Path, String)"
            + " or ImageContent.from(String base64Data, String mimeType)";

    static List<String> base64EncodeImageList(List<ImageContent> contentList) {
        return contentList.stream()
                .map(ImageContent::image)
                .map(ImageUtils::base64Image)
                .collect(Collectors.toList());
    }

    /**
     * The Ollama API takes images as base64 data only. An image given by URL is rejected rather than fetched on the
     * caller's behalf: downloading an {@code http(s)} URL or reading a {@code file:} URL here would let any URL that
     * reaches the model (from a user, a retrieved document, a persisted chat memory) make a request from inside the
     * application or disclose a local file. This mirrors langchain4j's own Ollama models since 1.24.1.
     */
    static String base64Image(Image image) {
        if (image.base64Data() != null && !image.base64Data().isEmpty()) {
            return image.base64Data();
        }
        if (image.url() == null) {
            throw new IllegalArgumentException("The image has neither base64 data nor a URL");
        }
        throw new UnsupportedFeatureException(IMAGE_URL_NOT_SUPPORTED);
    }
}
