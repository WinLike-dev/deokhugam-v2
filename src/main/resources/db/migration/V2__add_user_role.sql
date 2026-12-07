-- 사용자 권한(USER, ADMIN) 컬럼 추가

alter table users
    add column role varchar(20) not null default 'USER';
