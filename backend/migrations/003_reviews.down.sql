
-- Drop public links, preserving transcript and correction history on rollback.
UPDATE turns
SET result=jsonb_set(result,'{corrections}',(
    SELECT jsonb_agg(item || '{"card_id":null}'::jsonb ORDER BY ord)
    FROM jsonb_array_elements(result->'corrections') WITH ORDINALITY AS e(item,ord)
))
WHERE result IS NOT NULL AND jsonb_array_length(result->'corrections')>0;
DELETE FROM receipts WHERE operation='grade' OR operation LIKE 'dismiss:%';
DROP TABLE reviews, flashcards;
