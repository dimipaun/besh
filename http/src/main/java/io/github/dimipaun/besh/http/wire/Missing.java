package io.github.dimipaun.besh.http.wire;

/**
 * One entry of a 428 {@code missing[]} list. The JSON form carries only the fields its kind uses.
 *
 * @param kind {@code file}, {@code variable} or {@code confirm}
 * @param name the file path, the variable name, or the command name of a confirm item
 * @param upload the capability URL to PUT the file to ({@code file} only), else null
 * @param prompt the question to ask the user ({@code confirm} only), else null
 * @param token the confirmation token to send back as {@code Confirm} ({@code confirm} only), else null
 */
public record Missing(String kind, String name, String upload, String prompt, String token) {

    /**
     * Returns a missing file.
     *
     * @param name the path as typed
     * @param upload the upload URL
     * @return the item
     */
    public static Missing file(String name, String upload) {
        return new Missing("file", name, upload, null, null);
    }

    /**
     * Returns a missing variable.
     *
     * @param name the variable name
     * @return the item
     */
    public static Missing variable(String name) {
        return new Missing("variable", name, null, null, null);
    }

    /**
     * Returns a confirmation.
     *
     * @param name the command name
     * @param prompt the question
     * @param token the token
     * @return the item
     */
    public static Missing confirm(String name, String prompt, String token) {
        return new Missing("confirm", name, null, prompt, token);
    }
}
