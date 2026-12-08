-- 적용된 V7의 체크섬을 유지하면서 Hibernate 자동 명명 FK를 V7이 제거할 이름으로 맞춘다
do $$
declare
    existing_constraint text;
    canonical_exists boolean := false;
begin
    if to_regclass(format('%I.popular_books', current_schema())) is null
        or to_regclass(format('%I.outbox_events', current_schema())) is null
        or to_regclass(format('%I.processed_events', current_schema())) is not null then
        return;
    end if;

    for existing_constraint in
        select con.conname
        from pg_constraint con
        join pg_attribute source on source.attrelid = con.conrelid and con.conkey = array[source.attnum]
        join pg_attribute target on target.attrelid = con.confrelid and con.confkey = array[target.attnum]
        where con.contype = 'f'
          and con.conrelid = 'popular_books'::regclass
          and con.confrelid = 'books'::regclass
          and source.attname = 'book_id'
          and target.attname = 'id'
        order by (con.conname = 'fk_popular_books_book') desc
    loop
        if existing_constraint = 'fk_popular_books_book' then
            canonical_exists := true;
        elsif canonical_exists then
            execute format('alter table popular_books drop constraint %I', existing_constraint);
        else
            execute format(
                'alter table popular_books rename constraint %I to fk_popular_books_book',
                existing_constraint);
            canonical_exists := true;
        end if;
    end loop;
end $$;
