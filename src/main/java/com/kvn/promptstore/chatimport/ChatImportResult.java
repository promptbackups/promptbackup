package com.kvn.promptstore.chatimport;

import java.util.List;

/**
 * What an import of a history download or a Claude Code session did. {@code service} is "ChatGPT", "Claude",
 * "Claude Code" or "ChatGPT and Claude" (null when the file held no chats); {@code workspace} the workspace(s) used;
 * {@code problems} the first few reasons an exchange was skipped. For a Claude Code session {@code chats} is 1,
 * {@code savedByTool} counts the exchanges Claude Code had saved itself through PromptBackup's connection and
 * {@code inProgress} the last one while the session still runs (the next import adds it); both are part of
 * {@code exchanges}, and 0 for downloads. {@code pictures}: what became of a ChatGPT download's pictures.
 */
public record ChatImportResult(String service, String workspace, int chats, int exchanges, int added,
        int alreadyThere, int skipped, List<String> problems, int savedByTool, int inProgress, Pictures pictures) {

    /**
     * The pictures and voice clips a ChatGPT download's chats point at: {@code kept} the pictures stored (each once,
     * however many chats show it), {@code missing} the pictures the chats name that the download doesn't hold (they
     * stay "[image not imported]"), {@code voiceClips} the voice clips stored, {@code tooLarge} the files over the
     * size limit for stored files ({@code limitBytes}) and {@code unreadable} the ones that aren't an image or a sound
     * the app can show, neither stored; {@code filledIn} the chats imported before that got their pictures now;
     * {@code tooPacked} the files that unpack to far more than a picture or a sound does and {@code overLimit} the
     * ones past the most one import keeps, neither stored; {@code keptNew} and {@code voiceClipsNew} how many of the
     * kept ones weren't kept already (by an import before, or with a note); {@code notChosen} the pictures and
     * {@code voiceClipsNotChosen} the voice clips in a part of a split download that wasn't chosen
     * ({@code absentParts}: its file names, as far as they are known). All 0 for other imports.
     */
    public record Pictures(int kept, int missing, int voiceClips, int tooLarge, int unreadable, int filledIn,
            long limitBytes, int tooPacked, int overLimit, int keptNew, int voiceClipsNew, int notChosen,
            List<String> absentParts, int voiceClipsNotChosen) {
    }
}
