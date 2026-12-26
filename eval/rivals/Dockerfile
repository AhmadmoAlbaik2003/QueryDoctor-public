# The two rival tools, both pinned. They only advise: nothing here builds an index.
# Not the slim image, because Dexter needs a compiler for its parser.
FROM ruby:3.4-bookworm
# The parser of Dexter. A download can hang without an error, so each try has a time limit.
WORKDIR /gems
RUN for try in 1 2 3 4 5; do timeout 90 gem fetch pg_query:6.2.5 --platform ruby && exit 0; done; exit 1
RUN MAKEFLAGS=-j8 timeout 900 gem install --no-document pg:1.6.2 ./pg_query-6.2.5.gem pgdexter:0.6.3
ADD --checksum=sha256:0056508051a9363802f7b11a687a8e17852b3386428e0d2ca9c0f82d7d2c2ce4 --chmod=644 \
    https://raw.githubusercontent.com/supabase/index_advisor/b41d1f5f42f8909091edd6752d1f5006d6535db3/index_advisor--0.2.0--0.2.1.sql \
    /index_advisor.sql
COPY advise.rb /advise.rb
ENTRYPOINT ["ruby", "/advise.rb"]
