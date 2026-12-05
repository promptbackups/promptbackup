-- "Asked 3 times · Compare answers": the chats whose question has the same characters besides white space, whatever
-- their case, are found through this index. PromptRepository.SAME_QUESTION repeats the expression word for word, so
-- the lookup can use it.
create index idx_prompt_entry_question on prompt_entry (md5(lower(regexp_replace(prompt, '\s+', '', 'g'))));
