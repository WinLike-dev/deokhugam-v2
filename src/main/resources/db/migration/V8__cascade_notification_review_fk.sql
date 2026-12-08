-- 리뷰가 지워질 때 알림 행은 DB가 함께 지운다. 리뷰 하드 삭제가 알림 FK에 막히지 않게 한다
-- v1.0에서 Hibernate가 자동 명명한 FK가 남아 있을 수 있어 참조 관계로 찾아 모두 지운다
do $$
declare
    existing_constraint text;
begin
    for existing_constraint in
        select con.conname
        from pg_constraint con
        join pg_attribute source on source.attrelid = con.conrelid and con.conkey = array[source.attnum]
        join pg_attribute target on target.attrelid = con.confrelid and con.confkey = array[target.attnum]
        where con.contype = 'f'
          and con.conrelid = 'notifications'::regclass
          and con.confrelid = 'reviews'::regclass
          and source.attname = 'review_id'
          and target.attname = 'id'
    loop
        execute format('alter table notifications drop constraint %I', existing_constraint);
    end loop;
end $$;

alter table notifications
    add constraint fk_notifications_review foreign key (review_id) references reviews (id) on delete cascade;
