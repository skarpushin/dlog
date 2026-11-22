# MVP

What needs to be done for the first release:

1. Test usage with MariaDB
2. Test usage with PostgreSQL
2. Test usage with LocalDB for auth
3. Test usage with OIDC for auth
4. Test Stability and Fault tolerance of the new Netty implementation
5. Do some Resilience testing
6. TBD: README: Add notes regarding limits, logs TTL, clean-up logic, etc...
7. TBD: README: Add link to maven repository where dependencies can be downloaded 

=== BTL

1. Create docker-based image that can be used by docker-compose so that anyone can run and try it locally
2. Create some kind of ste-by-steb guide that can be used by people (or AIs) to setup this thing and try it locally