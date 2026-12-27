/** Replaces the control and bidirectional characters with which server text could rewrite a terminal. */
export const clean = (text: string): string =>
  text.replace(/[\u0000-\u0008\u000b-\u001f\u007f-\u009f\u202a-\u202e\u2066-\u2069]/g, '?');

/** `clean`, with every run of white space as one space. */
export const oneLine = (text: string): string => clean(text).replace(/\s+/g, ' ');
