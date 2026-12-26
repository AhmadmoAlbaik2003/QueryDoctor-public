# PostgreSQL 18 with HypoPG, both pinned. The package comes from the PostgreSQL project's
# own repository and is checked against its published SHA-256.
FROM postgres:18.7-bookworm
ADD --checksum=sha256:357e192c6fb79aee2166b18f244a923df05a55f27f0e8dc94611e66b5d67712e \
    https://apt.postgresql.org/pub/repos/apt/pool/main/h/hypopg/postgresql-18-hypopg_1.4.6-1.pgdg12+1_amd64.deb \
    /tmp/hypopg.deb
RUN dpkg -i /tmp/hypopg.deb && rm /tmp/hypopg.deb
COPY schema.sql seed.sql create-benchmark.sh /querydoctor/
COPY init/ /docker-entrypoint-initdb.d/
